package com.tracker.planner;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Builds and maintains a route↔stop index from GTFS static data.
 *
 * At startup, parses subway trips.txt, stop_times.txt and transfers.txt to build:
 *   - routeStops: routeId → ordered list of stop IDs on that route
 *   - stopRoutes: stopId → set of routes serving that stop
 *   - timetables: routeId → per-trip cumulative schedule (stop → seconds since trip start),
 *                 which lets us answer "how long from stop A to stop B on route R" for ANY pair
 *   - transfers: station → stations reachable on foot (from transfers.txt)
 *
 * Bus route data is added on demand from live Transit.land vehicle positions.
 */
@Slf4j
@Component
public class RouteStopIndex {

    /** routeId → ordered list of stop IDs for that route */
    private final Map<String, List<String>> routeStops = new ConcurrentHashMap<>();

    /** stopId → set of route IDs serving that stop */
    private final Map<String, Set<String>> stopRoutes = new ConcurrentHashMap<>();

    /** "routeId:fromStopId:toStopId" → explicit travel time in minutes (manual overrides) */
    private final Map<String, Integer> travelTimes = new ConcurrentHashMap<>();

    /** routeId → one timetable per representative trip (direction/terminal variant) */
    private final Map<String, List<TripTimetable>> timetables = new ConcurrentHashMap<>();

    /** base station id → (connected base station id → minimum transfer seconds), from transfers.txt */
    private final Map<String, Map<String, Integer>> transfers = new ConcurrentHashMap<>();

    /** tripId → routeId mapping (from trips.txt) */
    private final Map<String, String> tripToRoute = new HashMap<>();

    @PostConstruct
    public void init() {
        loadSubwayTrips();
        loadSubwayStopTimes();
        loadTransfers();
        log.info("RouteStopIndex ready: {} routes, {} stops with routes, {} timetables, {} transfer stations",
                routeStops.size(), stopRoutes.size(),
                timetables.values().stream().mapToInt(List::size).sum(), transfers.size());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // STOP ID HELPERS
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Returns the station-level ID for a stop: MTA platform IDs carry a trailing
     * direction letter ("127N", "127S") while the parent station is just "127".
     * No MTA parent station ID ends in N/S, so stripping is unambiguous.
     */
    public static String baseStopId(String stopId) {
        if (stopId == null) return "";
        int n = stopId.length();
        if (n > 1) {
            char last = stopId.charAt(n - 1);
            if (last == 'N' || last == 'S') return stopId.substring(0, n - 1);
        }
        return stopId;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // PUBLIC QUERY API
    // ═══════════════════════════════════════════════════════════════════════

    /** Get all routes serving a specific stop */
    public Set<String> getRoutesForStop(String stopId) {
        Set<String> routes = stopRoutes.get(stopId);
        if (routes != null) return routes;
        // Try parent stop (without N/S suffix)
        if (stopId != null && stopId.length() > 1) {
            String parent = stopId.substring(0, stopId.length() - 1);
            routes = stopRoutes.get(parent);
            if (routes != null) return routes;
        }
        return Set.of();
    }

    /** Get ordered stops for a route */
    public List<String> getStopsForRoute(String routeId) {
        return routeStops.getOrDefault(routeId, List.of());
    }

    /**
     * Estimated travel time in minutes between two stops on a route, or -1 if unknown.
     *
     * Lookup order:
     *   1. explicit entries added through {@link #addTravelTime}
     *   2. the GTFS schedule: cumulative time between the two stops in the same trip,
     *      direction-agnostic (works for parent IDs like "127" and platform IDs like "127S")
     */
    public int getTravelTime(String routeId, String fromStopId, String toStopId) {
        if (fromStopId == null || toStopId == null) return -1;

        String key = routeId + ":" + fromStopId + ":" + toStopId;
        Integer time = travelTimes.get(key);
        if (time != null) return time;
        // Try without direction suffix
        String fromBase = fromStopId.length() > 1 ? fromStopId.substring(0, fromStopId.length() - 1) : fromStopId;
        String toBase = toStopId.length() > 1 ? toStopId.substring(0, toStopId.length() - 1) : toStopId;
        time = travelTimes.get(routeId + ":" + fromBase + ":" + toBase);
        if (time != null) return time;

        return scheduledTravelTime(routeId, fromStopId, toStopId);
    }

    private int scheduledTravelTime(String routeId, String fromStopId, String toStopId) {
        List<TripTimetable> trips = timetables.get(routeId);
        if (trips == null) return -1;

        String fromBase = baseStopId(fromStopId);
        String toBase = baseStopId(toStopId);
        int best = -1;
        for (TripTimetable trip : trips) {
            int fromIdx = trip.baseIds().indexOf(fromBase);
            if (fromIdx < 0) continue;
            int toIdx = -1;
            for (int i = fromIdx + 1; i < trip.baseIds().size(); i++) {
                if (trip.baseIds().get(i).equals(toBase)) { toIdx = i; break; }
            }
            if (toIdx < 0) continue; // wrong direction for this trip, or not on it
            int seconds = trip.offsetsSeconds().get(toIdx) - trip.offsetsSeconds().get(fromIdx);
            int minutes = Math.max(1, (int) Math.round(seconds / 60.0));
            if (best < 0 || minutes < best) best = minutes;
        }
        return best;
    }

    /** Check if a route serves both stops (direct connection) */
    public boolean hasDirectConnection(String routeId, String fromStopId, String toStopId) {
        List<String> stops = routeStops.get(routeId);
        if (stops == null) return false;
        boolean foundFrom = false, foundTo = false;
        for (String s : stops) {
            if (s.equals(fromStopId) || s.startsWith(fromStopId) || fromStopId.startsWith(s)) foundFrom = true;
            if (s.equals(toStopId) || s.startsWith(toStopId) || toStopId.startsWith(s)) foundTo = true;
        }
        return foundFrom && foundTo;
    }

    /**
     * Stations connected to this one by an official walking transfer (transfers.txt).
     * Returned in sorted order: {@code Set.copyOf} iterates in a per-JVM random order, which made
     * the chosen transfer point flip between restarts whenever two options tied on travel time.
     */
    public Set<String> getTransferStops(String stopId) {
        Map<String, Integer> connected = transfers.get(baseStopId(stopId));
        return connected == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(connected.keySet()));
    }

    /** Official minimum transfer time in whole minutes (rounded up), or -1 if none is defined. */
    public int getTransferMinutes(String fromStopId, String toStopId) {
        Map<String, Integer> connected = transfers.get(baseStopId(fromStopId));
        if (connected == null) return -1;
        Integer seconds = connected.get(baseStopId(toStopId));
        return seconds == null ? -1 : (int) Math.ceil(seconds / 60.0);
    }

    /** Add bus route data (called by TransitLandFeedFetcher on demand) */
    public void addRoute(String routeId, List<String> stopIds) {
        // Merge with existing — don't replace
        List<String> existing = routeStops.computeIfAbsent(routeId, k -> Collections.synchronizedList(new ArrayList<>()));
        for (String stopId : stopIds) {
            if (!existing.contains(stopId)) {
                existing.add(stopId);
            }
            stopRoutes.computeIfAbsent(stopId, k -> ConcurrentHashMap.newKeySet()).add(routeId);
        }
    }

    /** Add travel time entry */
    public void addTravelTime(String routeId, String fromStop, String toStop, int minutes) {
        travelTimes.put(routeId + ":" + fromStop + ":" + toStop, minutes);
    }

    /**
     * Registers the schedule of one representative trip. {@code offsetsSeconds} holds, for each
     * stop in order, the seconds elapsed since the first stop of the trip.
     */
    public void addTripTimetable(String routeId, List<String> stopIds, List<Integer> offsetsSeconds) {
        if (stopIds.size() != offsetsSeconds.size() || stopIds.size() < 2) return;
        List<String> baseIds = stopIds.stream().map(RouteStopIndex::baseStopId).toList();
        timetables.computeIfAbsent(routeId, k -> new CopyOnWriteArrayList<>())
                .add(new TripTimetable(baseIds, List.copyOf(offsetsSeconds)));
    }

    /** Registers a one-way walking transfer between two stations. */
    public void addTransfer(String fromStopId, String toStopId, int minTransferSeconds) {
        String from = baseStopId(fromStopId);
        String to = baseStopId(toStopId);
        if (from.equals(to)) return;
        transfers.computeIfAbsent(from, k -> new ConcurrentHashMap<>()).put(to, minTransferSeconds);
    }

    public int getRouteCount() { return routeStops.size(); }
    public int getStopCount() { return stopRoutes.size(); }

    /** Returns all stop IDs that have at least one route (for proximity search) */
    public Set<String> getAllIndexedStopIds() {
        return stopRoutes.keySet();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // STARTUP LOADING — Subway GTFS
    // ═══════════════════════════════════════════════════════════════════════

    private void loadSubwayTrips() {
        try (InputStream is = getClass().getResourceAsStream("/gtfs-static/trips.txt")) {
            if (is == null) { log.warn("trips.txt not found"); return; }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String header = reader.readLine();
                if (header == null) return;
                String[] cols = header.split(",");
                int routeIdx = -1, tripIdx = -1;
                for (int i = 0; i < cols.length; i++) {
                    if ("route_id".equals(cols[i].trim())) routeIdx = i;
                    if ("trip_id".equals(cols[i].trim())) tripIdx = i;
                }
                if (routeIdx == -1 || tripIdx == -1) return;

                String line;
                while ((line = reader.readLine()) != null) {
                    String[] parts = line.split(",", -1);
                    if (parts.length > Math.max(routeIdx, tripIdx)) {
                        tripToRoute.put(parts[tripIdx].trim(), parts[routeIdx].trim());
                    }
                }
            }
            log.info("Loaded {} trip→route mappings from trips.txt", tripToRoute.size());
        } catch (Exception e) {
            log.error("Failed to load trips.txt: {}", e.getMessage());
        }
    }

    private void loadSubwayStopTimes() {
        try (InputStream is = getClass().getResourceAsStream("/gtfs-static/stop_times.txt")) {
            if (is == null) { log.warn("stop_times.txt not found"); return; }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String header = reader.readLine();
                if (header == null) return;
                String[] cols = header.split(",");
                int tripIdx = -1, stopIdx = -1, arrIdx = -1;
                for (int i = 0; i < cols.length; i++) {
                    switch (cols[i].trim()) {
                        case "trip_id" -> tripIdx = i;
                        case "stop_id" -> stopIdx = i;
                        case "arrival_time" -> arrIdx = i;
                    }
                }
                if (tripIdx == -1 || stopIdx == -1) return;

                // Track per-trip stop sequences for building route→stops and timetables.
                // One representative trip is kept per distinct stop pattern of each route.
                Set<String> routesProcessed = new HashSet<>();
                String currentTripId = null;
                List<StopTimeEntry> currentTripStops = new ArrayList<>();

                String line;
                while ((line = reader.readLine()) != null) {
                    String[] parts = line.split(",", -1);
                    if (parts.length <= Math.max(tripIdx, stopIdx)) continue;

                    String tripId = parts[tripIdx].trim();
                    String stopId = parts[stopIdx].trim();
                    String arrTime = arrIdx >= 0 && parts.length > arrIdx ? parts[arrIdx].trim() : "";

                    if (!tripId.equals(currentTripId)) {
                        // Process previous trip
                        if (currentTripId != null) {
                            processTrip(currentTripId, currentTripStops, routesProcessed);
                        }
                        currentTripId = tripId;
                        currentTripStops = new ArrayList<>();
                    }
                    currentTripStops.add(new StopTimeEntry(stopId, arrTime));
                }
                // Process last trip
                if (currentTripId != null) {
                    processTrip(currentTripId, currentTripStops, routesProcessed);
                }
            }
            log.info("Built route-stop index: {} subway routes", routeStops.size());
        } catch (Exception e) {
            log.error("Failed to load stop_times.txt: {}", e.getMessage());
        }
    }

    /** Loads official walking transfers (transfers.txt). Type 3 ("not possible") rows are skipped. */
    private void loadTransfers() {
        try (InputStream is = getClass().getResourceAsStream("/gtfs-static/transfers.txt")) {
            if (is == null) { log.warn("transfers.txt not found"); return; }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String header = reader.readLine();
                if (header == null) return;
                String[] cols = header.split(",");
                int fromIdx = -1, toIdx = -1, typeIdx = -1, timeIdx = -1;
                for (int i = 0; i < cols.length; i++) {
                    switch (cols[i].trim()) {
                        case "from_stop_id" -> fromIdx = i;
                        case "to_stop_id" -> toIdx = i;
                        case "transfer_type" -> typeIdx = i;
                        case "min_transfer_time" -> timeIdx = i;
                    }
                }
                if (fromIdx == -1 || toIdx == -1) return;

                int count = 0;
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] parts = line.split(",", -1);
                    if (parts.length <= Math.max(fromIdx, toIdx)) continue;
                    if (typeIdx >= 0 && parts.length > typeIdx && "3".equals(parts[typeIdx].trim())) continue;

                    int seconds = 180; // default when the file gives no time
                    if (timeIdx >= 0 && parts.length > timeIdx && !parts[timeIdx].isBlank()) {
                        try { seconds = Integer.parseInt(parts[timeIdx].trim()); } catch (NumberFormatException ignored) { }
                    }
                    addTransfer(parts[fromIdx].trim(), parts[toIdx].trim(), seconds);
                    count++;
                }
                log.info("Loaded {} station transfers from transfers.txt", count);
            }
        } catch (Exception e) {
            log.error("Failed to load transfers.txt: {}", e.getMessage());
        }
    }

    private void processTrip(String tripId, List<StopTimeEntry> stops, Set<String> routesProcessed) {
        String routeId = tripToRoute.get(tripId);
        if (routeId == null) return;

        List<String> stopIds = stops.stream().map(s -> s.stopId).toList();

        // Always build stop→routes index (even for repeated trips)
        for (String stopId : stopIds) {
            stopRoutes.computeIfAbsent(stopId, k -> ConcurrentHashMap.newKeySet()).add(routeId);
            if (stopId.length() > 1) {
                String parent = stopId.substring(0, stopId.length() - 1);
                stopRoutes.computeIfAbsent(parent, k -> ConcurrentHashMap.newKeySet()).add(routeId);
            }
        }

        // Process each distinct STOP PATTERN once per route. Keying on the terminal alone (as before)
        // dropped patterns: e.g. the first 3-train trip ending at 301N is a 10-stop overnight pattern
        // that skips the stations between 132 and 120, so the 34-stop daytime pattern ending at the
        // same terminal was never recorded and those trips fell back to a geographic guess.
        String patternKey = routeId + ":" + String.join(",", stopIds);
        if (!routesProcessed.add(patternKey)) return;

        // Merge stops into route stop list
        List<String> existing = routeStops.computeIfAbsent(routeId, k -> Collections.synchronizedList(new ArrayList<>()));
        for (String sid : stopIds) {
            if (!existing.contains(sid)) existing.add(sid);
        }

        // Record the cumulative schedule so ANY stop pair on this trip has a travel time
        List<String> timetableStops = new ArrayList<>();
        List<Integer> offsets = new ArrayList<>();
        int firstSeconds = -1;
        for (StopTimeEntry entry : stops) {
            int seconds = parseTimeToSeconds(entry.arrivalTime);
            if (seconds < 0) continue;
            if (firstSeconds < 0) firstSeconds = seconds;
            timetableStops.add(entry.stopId);
            offsets.add(seconds - firstSeconds);
        }
        addTripTimetable(routeId, timetableStops, offsets);
    }

    /** Parses GTFS "HH:MM:SS" (hours may exceed 23) into seconds, or -1 when malformed. */
    private int parseTimeToSeconds(String time) {
        try {
            String[] parts = time.split(":");
            return Integer.parseInt(parts[0].trim()) * 3600
                    + Integer.parseInt(parts[1].trim()) * 60
                    + (parts.length > 2 ? Integer.parseInt(parts[2].trim()) : 0);
        } catch (Exception e) {
            return -1;
        }
    }

    private record StopTimeEntry(String stopId, String arrivalTime) {}

    /** Schedule of one representative trip; {@code baseIds} are station-level IDs. */
    private record TripTimetable(List<String> baseIds, List<Integer> offsetsSeconds) {}
}
