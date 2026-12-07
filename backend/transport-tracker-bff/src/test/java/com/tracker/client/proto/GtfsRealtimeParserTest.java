package com.tracker.client.proto;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.Position;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeEvent;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import com.google.transit.realtime.GtfsRealtime.VehicleDescriptor;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition.OccupancyStatus;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition.VehicleStopStatus;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;

class GtfsRealtimeParserTest {

    private StopNameResolver stopNameResolver;
    private GtfsRealtimeParser parser;

    @BeforeEach
    void setUp() {
        stopNameResolver = mock(StopNameResolver.class);
        when(stopNameResolver.resolve(anyString())).thenAnswer(inv -> "Stop-" + inv.getArgument(0));
        when(stopNameResolver.getCoordinates(anyString())).thenReturn(new double[]{40.0, -73.0});
        parser = new GtfsRealtimeParser(stopNameResolver);
    }

    private FeedMessage.Builder feedBuilder() {
        return FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder()
                        .setGtfsRealtimeVersion("2.0")
                        .setTimestamp(Instant.now().getEpochSecond())
                        .build());
    }

    // ── parse(byte[], routeId) — VehiclePosition entities ──────────────────

    @Test
    void parse_nullBytes_returnsEmpty() {
        assertThat(parser.parse(null, "L")).isEmpty();
    }

    @Test
    void parse_emptyBytes_returnsEmpty() {
        assertThat(parser.parse(new byte[0], "L")).isEmpty();
    }

    @Test
    void parse_vehiclePositionForMatchingRoute() {
        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setVehicle(VehicleDescriptor.newBuilder().setId("veh-1").build())
                        .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("trip-1").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .setStopId("L06N")
                        .setOccupancyStatus(OccupancyStatus.FULL)
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("e1").setVehicle(vp).build())
                .build();

        List<VehiclePosition> result = parser.parse(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        VehiclePosition out = result.get(0);
        assertThat(out.getVehicleId()).isEqualTo("veh-1");
        assertThat(out.getNextStop()).isEqualTo("L06N");
        assertThat(out.getCrowding()).isEqualTo(CrowdingLevel.HIGH);
    }

    @Test
    void parse_filtersOutNonMatchingRoute() {
        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setRouteId("A").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("e1").setVehicle(vp).build())
                .build();

        assertThat(parser.parse(feed.toByteArray(), "L")).isEmpty();
    }

    @Test
    void parse_enrichesDelayFromTripUpdateIndex_marksDisruptedWhenStoppedAndLate() {
        // TripUpdate carries a large departure delay (420s = 7 min) for trip-1
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("trip-1").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L06N")
                        .setDeparture(StopTimeEvent.newBuilder().setDelay(420).build())
                        .build())
                .build();

        // VehiclePosition for same trip, STOPPED_AT -> disrupted since delay 7 > 5
        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("trip-1").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .setCurrentStatus(VehicleStopStatus.STOPPED_AT)
                        .setStopId("L06N")
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .addEntity(FeedEntity.newBuilder().setId("vp1").setVehicle(vp).build())
                .build();

        List<VehiclePosition> result = parser.parse(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getDelayMinutes()).isEqualTo(7);
        assertThat(result.get(0).isDisrupted()).isTrue();
        assertThat(result.get(0).getEta()).contains("late");
    }

    @Test
    void parse_vehicleWithNoStopId_usesInTransitLabel() {
        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setRouteId("L").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("entity-xyz").setVehicle(vp).build())
                .build();

        List<VehiclePosition> result = parser.parse(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getNextStop()).isEqualTo("In transit");
        assertThat(result.get(0).getVehicleId()).isEqualTo("entity-xyz"); // falls back to entity id
        assertThat(result.get(0).getEta()).isEqualTo("On schedule");
    }

    @Test
    void parse_invalidBytes_throwsRuntimeException() {
        byte[] garbage = {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x7F};
        assertThatThrownBy(() -> parser.parse(garbage, "L"))
                .isInstanceOf(RuntimeException.class);
    }

    // ── parseFromTripUpdates(byte[], routeId) ──────────────────────────────

    @Test
    void parseFromTripUpdates_nullBytes_returnsEmpty() {
        assertThat(parser.parseFromTripUpdates(null, "L")).isEmpty();
    }

    @Test
    void parseFromTripUpdates_derivesPositionFromFutureStops() {
        long now = Instant.now().getEpochSecond();
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("136200_L..N").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L01N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 60).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L02N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 120).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L03N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 300).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        VehiclePosition out = result.get(0);
        assertThat(out.getVehicleId()).contains("L");
        assertThat(out.getEta()).contains("Next");
        assertThat(out.getCrowding()).isEqualTo(CrowdingLevel.LOW);
    }

    @Test
    void parseFromTripUpdates_filtersByRoute() {
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("A").setTripId("t").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder().setStopId("A01").build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .build();

        assertThat(parser.parseFromTripUpdates(feed.toByteArray(), "L")).isEmpty();
    }

    @Test
    void parseFromTripUpdates_emptyStopUpdates_skipsTrip() {
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("t").build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .build();

        assertThat(parser.parseFromTripUpdates(feed.toByteArray(), "L")).isEmpty();
    }

    @Test
    void parseFromTripUpdates_buildsHeadsignLabelForNumberedRoute() {
        long now = Instant.now().getEpochSecond();
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("1").setTripId("136200_1..N").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("101")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 30).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("103N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 90).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), "1");

        assertThat(result).hasSize(1);
        // Northbound route "1" -> headsign "Van Cortlandt Park-242 St"
        assertThat(result.get(0).getVehicleId()).contains("1");
        assertThat(result.get(0).getVehicleId()).contains("Van Cortlandt Park");
    }

    @Test
    void parseFromTripUpdates_onlyPastStops_usesCurrentAsNextFallback() {
        long now = Instant.now().getEpochSecond();
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("t").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L01N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 120).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getEta()).contains("Departing");
    }

    @Test
    void parseFromTripUpdates_highDelay_marksDisrupted() {
        long now = Instant.now().getEpochSecond();
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("A").setTripId("x_A..S").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("A01S")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 10).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("A02S")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 180).setDelay(600).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu1").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), "A");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getDelayMinutes()).isEqualTo(10); // 600s
        assertThat(result.get(0).isDisrupted()).isTrue();
        assertThat(result.get(0).getEta()).contains("delay");
    }

    @Test
    void parse_fewSeatsOccupancy_mapsToMedium() {
        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setRouteId("L").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .setOccupancyStatus(OccupancyStatus.FEW_SEATS_AVAILABLE)
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("e1").setVehicle(vp).build())
                .build();

        List<VehiclePosition> result = parser.parse(feed.toByteArray(), "L");

        assertThat(result.get(0).getCrowding()).isEqualTo(CrowdingLevel.MEDIUM);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "1", "2", "3", "4", "5", "6", "7", "A", "B", "C", "D", "E", "F",
            "G", "J", "L", "M", "N", "Q", "R", "S", "W", "Z"})
    void parseFromTripUpdates_coversHeadsignForEachRoute(String route) {
        long now = Instant.now().getEpochSecond();
        // Northbound suffix "N" exercises the north branch of getHeadsign
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId(route).setTripId("111_" + route + "..N").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId(route + "01N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 20).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId(route + "02N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 100).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), route);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getVehicleId()).contains(route);
    }

    @Test
    void parseFromTripUpdates_southboundHeadsign() {
        long now = Instant.now().getEpochSecond();
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("111_L..S").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L01S")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 20).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L02S")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 100).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
    }

    @Test
    void parseFromTripUpdates_sameStationName_usesSecondStopForEta() {
        // current and next resolve to the same name -> ETA uses the second future stop
        when(stopNameResolver.resolve("L01N")).thenReturn("Union Sq");
        when(stopNameResolver.resolve("L01S")).thenReturn("Union Sq"); // same name, different platform
        when(stopNameResolver.resolve("L02N")).thenReturn("Bedford Av");

        long now = Instant.now().getEpochSecond();
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("111_L..N").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L01N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now - 10).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L01S")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 60).build())
                        .build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L02N")
                        .setArrival(StopTimeEvent.newBuilder().setTime(now + 240).build())
                        .build())
                .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu").setTripUpdate(tu).build())
                .build();

        List<VehiclePosition> result = parser.parseFromTripUpdates(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getEta()).contains("Bedford Av");
    }

    @Test
    void parse_delayFromArrivalWhenDepartureMissing() {
        // TripUpdate with only an arrival delay exercises the arrival-fallback in extractDelay
        TripUpdate tu = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("trip-1").build())
                .addStopTimeUpdate(StopTimeUpdate.newBuilder()
                        .setStopId("L06N")
                        .setArrival(StopTimeEvent.newBuilder().setDelay(120).build())
                        .build())
                .build();

        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setRouteId("L").setTripId("trip-1").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("tu").setTripUpdate(tu).build())
                .addEntity(FeedEntity.newBuilder().setId("vp").setVehicle(vp).build())
                .build();

        List<VehiclePosition> result = parser.parse(feed.toByteArray(), "L");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getDelayMinutes()).isEqualTo(2); // 120s
    }

    @Test
    void parse_noOccupancy_defaultsToLow() {
        com.google.transit.realtime.GtfsRealtime.VehiclePosition vp =
                com.google.transit.realtime.GtfsRealtime.VehiclePosition.newBuilder()
                        .setTrip(TripDescriptor.newBuilder().setRouteId("L").build())
                        .setPosition(Position.newBuilder().setLatitude(40.7f).setLongitude(-73.9f).build())
                        .build();

        FeedMessage feed = feedBuilder()
                .addEntity(FeedEntity.newBuilder().setId("e1").setVehicle(vp).build())
                .build();

        List<VehiclePosition> result = parser.parse(feed.toByteArray(), "L");

        assertThat(result.get(0).getCrowding()).isEqualTo(CrowdingLevel.LOW);
    }
}
