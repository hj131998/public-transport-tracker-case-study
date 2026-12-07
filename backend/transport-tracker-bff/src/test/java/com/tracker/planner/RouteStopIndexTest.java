package com.tracker.planner;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the public mutators/lookups directly without the GTFS classpath load.
 */
class RouteStopIndexTest {

    private final RouteStopIndex index = new RouteStopIndex();

    @Test
    void addRoute_indexesStopsAndRoutes() {
        index.addRoute("L", List.of("L01", "L02", "L03"));

        assertThat(index.getStopsForRoute("L")).containsExactly("L01", "L02", "L03");
        assertThat(index.getRoutesForStop("L01")).containsExactly("L");
        assertThat(index.getRouteCount()).isEqualTo(1);
        assertThat(index.getStopCount()).isEqualTo(3);
        assertThat(index.getAllIndexedStopIds()).containsExactlyInAnyOrder("L01", "L02", "L03");
    }

    @Test
    void addRoute_mergesWithoutDuplicates() {
        index.addRoute("L", List.of("L01", "L02"));
        index.addRoute("L", List.of("L02", "L03"));

        assertThat(index.getStopsForRoute("L")).containsExactly("L01", "L02", "L03");
    }

    @Test
    void getStopsForRoute_unknownRouteReturnsEmpty() {
        assertThat(index.getStopsForRoute("UNKNOWN")).isEmpty();
    }

    @Test
    void getRoutesForStop_fallsBackToParentStop() {
        index.addRoute("L", List.of("L01"));

        // "L01N" is not indexed; parent "L01" is
        assertThat(index.getRoutesForStop("L01N")).containsExactly("L");
    }

    @Test
    void getRoutesForStop_unknownReturnsEmpty() {
        assertThat(index.getRoutesForStop("ZZZ")).isEmpty();
    }

    @Test
    void travelTime_exactAndDirectionStrippedLookup() {
        index.addTravelTime("L", "L01", "L02", 4);

        assertThat(index.getTravelTime("L", "L01", "L02")).isEqualTo(4);
        // Direction-suffixed stops fall back to base-stop key
        assertThat(index.getTravelTime("L", "L01N", "L02N")).isEqualTo(4);
        assertThat(index.getTravelTime("L", "X01", "X02")).isEqualTo(-1);
    }

    @Test
    void hasDirectConnection_trueWhenBothStopsOnRoute() {
        index.addRoute("L", List.of("L01", "L02", "L03"));

        assertThat(index.hasDirectConnection("L", "L01", "L03")).isTrue();
    }

    @Test
    void hasDirectConnection_falseForUnknownRoute() {
        assertThat(index.hasDirectConnection("UNKNOWN", "A", "B")).isFalse();
    }

    @Test
    void hasDirectConnection_falseWhenOnlyOneStopPresent() {
        index.addRoute("L", List.of("L01", "L02"));

        assertThat(index.hasDirectConnection("L", "L01", "ZZZ")).isFalse();
    }

    // ── Regression tests: cumulative schedule travel time ───────────────────

    /** A northbound trip: 101N at 0s, 103N at +90s, 104N at +240s, 106N at +600s. */
    private void addNorthboundTrip() {
        index.addTripTimetable("1",
                List.of("101N", "103N", "104N", "106N"),
                List.of(0, 90, 240, 600));
    }

    @Test
    void travelTime_isCumulativeAcrossNonAdjacentStops() {
        addNorthboundTrip();

        assertThat(index.getTravelTime("1", "101N", "103N")).isEqualTo(2);  // 90s  -> 1.5 -> 2
        assertThat(index.getTravelTime("1", "101N", "106N")).isEqualTo(10); // 600s, NOT -1
        assertThat(index.getTravelTime("1", "103N", "106N")).isEqualTo(9);  // 510s = 8.5 -> rounds to 9
    }

    @Test
    void travelTime_worksWithParentStationIds() {
        addNorthboundTrip();

        assertThat(index.getTravelTime("1", "101", "106")).isEqualTo(10);
    }

    @Test
    void travelTime_isDirectionAgnostic_viaOppositeDirectionTrip() {
        addNorthboundTrip();
        // southbound trip of the same line: 106S at 0s -> 101S at +600s
        index.addTripTimetable("1", List.of("106S", "104S", "103S", "101S"), List.of(0, 360, 510, 600));

        assertThat(index.getTravelTime("1", "106", "101")).isEqualTo(10);
        assertThat(index.getTravelTime("1", "101S", "106N")).isEqualTo(10); // mixed platform IDs
    }

    @Test
    void travelTime_isAtLeastOneMinute() {
        index.addTripTimetable("1", List.of("A1N", "A2N"), List.of(0, 20));

        assertThat(index.getTravelTime("1", "A1N", "A2N")).isEqualTo(1);
    }

    @Test
    void travelTime_takesFastestOfSeveralTrips() {
        index.addTripTimetable("1", List.of("A1N", "A2N"), List.of(0, 600));
        index.addTripTimetable("1", List.of("A1N", "A2N"), List.of(0, 300));

        assertThat(index.getTravelTime("1", "A1N", "A2N")).isEqualTo(5);
    }

    @Test
    void travelTime_unknownWhenStopNotOnRouteOrNullOrWrongRoute() {
        addNorthboundTrip();

        assertThat(index.getTravelTime("1", "101N", "ZZZ")).isEqualTo(-1);
        assertThat(index.getTravelTime("2", "101N", "106N")).isEqualTo(-1);
        assertThat(index.getTravelTime("1", null, "106N")).isEqualTo(-1);
        assertThat(index.getTravelTime("1", "101N", null)).isEqualTo(-1);
    }

    @Test
    void explicitTravelTime_takesPrecedenceOverSchedule() {
        addNorthboundTrip();
        index.addTravelTime("1", "101N", "106N", 99);

        assertThat(index.getTravelTime("1", "101N", "106N")).isEqualTo(99);
    }

    @Test
    void addTripTimetable_ignoresMalformedInput() {
        index.addTripTimetable("1", List.of("A1N"), List.of(0));               // single stop
        index.addTripTimetable("1", List.of("A1N", "A2N"), List.of(0));        // size mismatch

        assertThat(index.getTravelTime("1", "A1N", "A2N")).isEqualTo(-1);
    }

    // ── Regression tests: transfers.txt ────────────────────────────────────

    @Test
    void transfers_areStoredByStationAndQueryableWithPlatformIds() {
        index.addTransfer("127", "725", 180);
        index.addTransfer("127", "R16", 300);

        assertThat(index.getTransferStops("127")).containsExactlyInAnyOrder("725", "R16");
        assertThat(index.getTransferStops("127N")).containsExactlyInAnyOrder("725", "R16");
        assertThat(index.getTransferMinutes("127S", "725N")).isEqualTo(3);
        assertThat(index.getTransferMinutes("127", "R16")).isEqualTo(5);
    }

    @Test
    void transferMinutes_roundsUpToWholeMinutes() {
        index.addTransfer("A", "B", 61);

        assertThat(index.getTransferMinutes("A", "B")).isEqualTo(2);
    }

    @Test
    void transfers_unknownStationHasNone() {
        assertThat(index.getTransferStops("NOPE")).isEmpty();
        assertThat(index.getTransferMinutes("NOPE", "X")).isEqualTo(-1);
        index.addTransfer("127", "725", 180);
        assertThat(index.getTransferMinutes("127", "NOPE")).isEqualTo(-1);
    }

    @Test
    void transfers_selfTransfersAreIgnored() {
        index.addTransfer("127", "127", 0);
        index.addTransfer("127N", "127S", 0);

        assertThat(index.getTransferStops("127")).isEmpty();
    }

    // ── Regression tests: base stop id ─────────────────────────────────────

    @Test
    void baseStopId_stripsOnlyDirectionLetters() {
        assertThat(RouteStopIndex.baseStopId("127N")).isEqualTo("127");
        assertThat(RouteStopIndex.baseStopId("127S")).isEqualTo("127");
        assertThat(RouteStopIndex.baseStopId("127")).isEqualTo("127");
        assertThat(RouteStopIndex.baseStopId("A27")).isEqualTo("A27");
        assertThat(RouteStopIndex.baseStopId("101014")).isEqualTo("101014"); // bus stop
        assertThat(RouteStopIndex.baseStopId("N")).isEqualTo("N");           // too short to strip
        assertThat(RouteStopIndex.baseStopId(null)).isEmpty();
    }
}
