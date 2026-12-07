#!/usr/bin/env node
/**
 * Deterministic mock of the two upstream feeds the BFF depends on:
 *
 *   1. Transit.land GTFS-RT JSON   GET /feeds/{feedKey}/download_latest_rt/{trip_updates|vehicle_positions|alerts}.json
 *   2. MTA GTFS-RT protobuf        GET /Dataservice/mtagtfsfeeds/nyct%2F{gtfs|gtfs-l|gtfs-ace|gtfs-nqrw}
 *
 * Data comes from scenarios.json and is rendered relative to the time of each request, so
 * timestamps and arrival times never go stale. No npm dependencies.
 *
 * Control endpoints (to test graceful degradation without killing the process):
 *   GET /__control?mta=down|up          make the MTA endpoint return HTTP 503
 *   GET /__control?transitland=down|up  make the Transit.land endpoints return HTTP 503
 *   GET /__state                        show current switches and request counters
 *   GET /__health                       liveness
 *
 * Usage:  node server.js [port]        (default 9099)
 */
const http = require('http');
const fs = require('fs');
const path = require('path');

const PORT = Number(process.argv[2] || process.env.PORT || 9099);
const scenarios = JSON.parse(fs.readFileSync(path.join(__dirname, 'scenarios.json'), 'utf8'));

const state = { mtaDown: false, transitLandDown: false, requests: { mta: 0, transitLand: 0 } };

// ───────────────────────── Transit.land JSON ─────────────────────────

function nowSeconds() { return Math.floor(Date.now() / 1000); }

function routesFor(feedKey) {
  const feed = scenarios.transitLand[feedKey];
  return feed && feed.routes ? Object.entries(feed.routes) : [];
}

function buildTripUpdates(feedKey) {
  const entity = [];
  for (const [routeId, route] of routesFor(feedKey)) {
    for (const v of route.vehicles) {
      entity.push({
        id: `tu-${v.id}`,
        tripUpdate: {
          trip: { tripId: v.tripId, routeId },
          stopTimeUpdate: [{ stopId: v.stopId, departure: { delay: v.delaySeconds || 0 } }],
        },
      });
    }
  }
  return { header: { gtfsRealtimeVersion: '2.0', timestamp: nowSeconds() }, entity };
}

function buildVehiclePositions(feedKey) {
  const entity = [];
  for (const [routeId, route] of routesFor(feedKey)) {
    for (const v of route.vehicles) {
      entity.push({
        id: v.id,
        vehicle: {
          trip: { tripId: v.tripId, routeId },
          vehicle: { id: v.id },
          position: { latitude: v.lat, longitude: v.lon },
          currentStatus: v.status,
          stopId: v.stopId,
          occupancyStatus: v.occupancy,
          timestamp: nowSeconds() - (v.ageSeconds || 0),
        },
      });
    }
  }
  return { header: { gtfsRealtimeVersion: '2.0', timestamp: nowSeconds() }, entity };
}

function buildAlerts(feedKey) {
  // The NYC alert feed holds the alerts; other cities use their own feed's "alerts" list.
  const feed = scenarios.transitLand[feedKey];
  const list = feed && feed.alerts ? feed.alerts : [];
  const entity = list.map((a, i) => ({
    id: `alert-${i}`,
    alert: {
      headerText: { translation: [{ text: a.header, language: 'en' }] },
      descriptionText: { translation: [{ text: a.description, language: 'en' }] },
      informedEntity: (a.routes || []).map((r) => ({ routeId: r })),
    },
  }));
  return { header: { gtfsRealtimeVersion: '2.0', timestamp: nowSeconds() }, entity };
}

// ───────────────────────── MTA protobuf (hand-rolled encoder) ─────────────────────────
// Only the handful of GTFS-RT fields the parser reads are emitted.
//   FeedMessage  { 1: header, 2: entity* }            FeedHeader { 1: version, 3: timestamp }
//   FeedEntity   { 1: id, 3: trip_update }            TripUpdate { 1: trip, 2: stop_time_update* }
//   TripDescriptor { 1: trip_id, 5: route_id }        StopTimeUpdate { 2: arrival, 4: stop_id }
//   StopTimeEvent { 1: delay, 2: time }

function varint(n) {
  if (n < 0) throw new Error('negative values are not supported by this encoder: ' + n);
  const bytes = [];
  while (n >= 128) { bytes.push((n % 128) | 128); n = Math.floor(n / 128); }
  bytes.push(n);
  return Buffer.from(bytes);
}
const tag = (field, wire) => varint(field * 8 + wire);
const uintField = (field, n) => Buffer.concat([tag(field, 0), varint(n)]);
const strField = (field, s) => { const b = Buffer.from(s, 'utf8'); return Buffer.concat([tag(field, 2), varint(b.length), b]); };
const msgField = (field, buf) => Buffer.concat([tag(field, 2), varint(buf.length), buf]);

function buildMtaFeed(feedName) {
  const routeIds = scenarios.mta.feeds[feedName];
  if (!routeIds) return null;
  const now = nowSeconds();

  const header = Buffer.concat([strField(1, '2.0'), uintField(3, now)]);
  const parts = [msgField(1, header)];

  scenarios.mta.trips.filter((t) => routeIds.includes(t.routeId)).forEach((trip, i) => {
    const tripDescriptor = Buffer.concat([strField(1, trip.tripId), strField(5, trip.routeId)]);
    const stopUpdates = trip.stops.map((s) => {
      const eventParts = [];
      if (s.delaySeconds) eventParts.push(uintField(1, s.delaySeconds));
      eventParts.push(uintField(2, now + s.offsetSeconds));
      const arrival = Buffer.concat(eventParts);
      return msgField(2, Buffer.concat([msgField(2, arrival), strField(4, s.stopId)]));
    });
    const tripUpdate = Buffer.concat([msgField(1, tripDescriptor), ...stopUpdates]);
    const entity = Buffer.concat([strField(1, `mta-${feedName}-${i}`), msgField(3, tripUpdate)]);
    parts.push(msgField(2, entity));
  });
  return Buffer.concat(parts);
}

// ───────────────────────── HTTP server ─────────────────────────

function sendJson(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(text) });
  res.end(text);
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, `http://${req.headers.host}`);
  const rawPath = req.url.split('?')[0];
  const log = (msg) => console.log(`${new Date().toISOString()} ${req.method} ${req.url} -> ${msg}`);

  if (url.pathname === '/__health') return sendJson(res, 200, { status: 'UP' });
  if (url.pathname === '/__state') return sendJson(res, 200, state);
  if (url.pathname === '/__control') {
    if (url.searchParams.has('mta')) state.mtaDown = url.searchParams.get('mta') === 'down';
    if (url.searchParams.has('transitland')) state.transitLandDown = url.searchParams.get('transitland') === 'down';
    log('control');
    return sendJson(res, 200, state);
  }

  // MTA protobuf. Path arrives with %2F intact: /Dataservice/mtagtfsfeeds/nyct%2Fgtfs-l
  const mta = /^\/Dataservice\/mtagtfsfeeds\/nyct(?:%2F|\/)([\w-]+)$/i.exec(rawPath);
  if (mta) {
    state.requests.mta++;
    if (state.mtaDown) { log('503 (simulated outage)'); res.writeHead(503); return res.end('MTA down'); }
    const body = buildMtaFeed(mta[1]);
    if (!body) { log('404 unknown feed'); res.writeHead(404); return res.end('unknown feed'); }
    log(`200 protobuf ${body.length}B`);
    res.writeHead(200, { 'Content-Type': 'application/x-protobuf', 'Content-Length': body.length });
    return res.end(body);
  }

  // Transit.land JSON
  const tl = /^\/feeds\/([^/]+)\/download_latest_rt\/(trip_updates|vehicle_positions|alerts)\.json$/.exec(rawPath);
  if (tl) {
    state.requests.transitLand++;
    if (state.transitLandDown) { log('503 (simulated outage)'); res.writeHead(503); return res.end('Transit.land down'); }
    const feedKey = decodeURIComponent(tl[1]);
    const builders = { trip_updates: buildTripUpdates, vehicle_positions: buildVehiclePositions, alerts: buildAlerts };
    const body = builders[tl[2]](feedKey);
    log(`200 json ${tl[2]} entities=${body.entity.length}`);
    return sendJson(res, 200, body);
  }

  log('404');
  res.writeHead(404);
  res.end('not found');
});

server.listen(PORT, () => {
  console.log(`Mock feed server listening on http://localhost:${PORT}`);
  console.log('  Transit.land : /feeds/{feedKey}/download_latest_rt/{trip_updates|vehicle_positions|alerts}.json');
  console.log('  MTA protobuf : /Dataservice/mtagtfsfeeds/nyct%2F{gtfs|gtfs-l|gtfs-ace|gtfs-nqrw}');
  console.log('  Control      : /__control?mta=down|up&transitland=down|up   /__state   /__health');
});
