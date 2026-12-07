package com.tracker.planner;

import com.tracker.client.TransitLandFeedFetcher;
import com.tracker.client.proto.StopNameResolver;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end planner tests against the bundled MTA GTFS static data (stops, trips, stop_times,
 * transfers). Stop IDs here are the same ones the frontend sends from the stop search box,
 * so this doubles as a regression suite for the route calculation bugs:
 *
 *   127 → 725      Times Sq 1/2/3 → 7, 27 m apart: previously returned nothing (nearby cap of 5)
 *   101S → 142S    1 train end to end: previously 77 min (geographic guess) instead of schedule time
 *   L03 → 127      previously offered an 82 min detour "via Livonia Av"
 *   701 → D43      7X/FX were labelled BUS
 */
class RoutePlannerRealDataTest {

    private static RouteStopIndex index;
    private static StopNameResolver names;
    private static RoutePlannerEngine engine;

    @BeforeAll
    static void loadRealData() {
        names = new StopNameResolver();
        names.init();
        index = new RouteStopIndex();
        index.init();
        TransitLandFeedFetcher fetcher = mock(TransitLandFeedFetcher.class);
        when(fetcher.getVehiclesForRouteExact(anyString(), anyString())).thenReturn(List.of());
        engine = new RoutePlannerEngine(index, names, fetcher);
    }

    @Test
    void transfersFile_isLoaded() {
        assertThat(index.getTransferStops("127")).contains("725", "R16", "902", "A27");
        assertThat(index.getTransferMinutes("127", "725")).isEqualTo(3);
        assertThat(index.getTransferMinutes("127", "A27")).isEqualTo(5);
    }

    @Test
    void timesSquareComplexes_areConnected_1_2_3_to_7() {
        List<RouteOption> options = engine.planRoute("127", "725");

        assertThat(options).isNotEmpty();
        assertThat(options).allMatch(o -> o.getType().equals("TRANSFER"));
        assertThat(options).extracting(RouteOption::getRouteId)
                .anyMatch(id -> id.endsWith("→ 7") || id.endsWith("→ 7X"));
        // Walking between the two Times Sq complexes takes ~3 minutes, nowhere near a long ride
        assertThat(options.get(0).getTravelMinutes()).isLessThan(15);
    }

    @Test
    void oneTrainEndToEnd_usesScheduleNotGeographicGuess() {
        List<RouteOption> options = engine.planRoute("101", "142");

        assertThat(options).hasSize(1);
        RouteOption direct = options.get(0);
        assertThat(direct.getType()).isEqualTo("DIRECT");
        assertThat(direct.getRouteId()).isEqualTo("1");
        // Sum of the published hop times is ~58 min; the old straight-line guess said 77
        assertThat(direct.getTravelMinutes()).isBetween(45, 70).isNotEqualTo(77);
    }

    @Test
    void expressTrainTime_isAboutTheSameInBothDirections_regressionForDroppedPatterns() {
        // The daytime northbound 3-train pattern ends at the same terminal as an overnight pattern that
        // skips these stations. Only the first pattern per terminal used to be kept, so the northbound
        // time (23 min) was a geographic guess while the southbound one (10 min) came from the schedule.
        int southbound = index.getTravelTime("3", "120", "132");
        int northbound = index.getTravelTime("3", "132", "120");

        assertThat(southbound).isBetween(8, 14);
        assertThat(northbound).isBetween(8, 14);
        assertThat(Math.abs(southbound - northbound)).isLessThanOrEqualTo(3);
    }

    @Test
    void scheduledTravelTime_existsForFarApartStops_andIsSymmetric() {
        int south = index.getTravelTime("1", "101", "142");
        int north = index.getTravelTime("1", "142", "101");

        assertThat(south).isPositive();
        assertThat(north).isPositive();
        assertThat(Math.abs(south - north)).isLessThanOrEqualTo(10);
    }

    @Test
    void platformSuffixes_doNotChangeTheResult() {
        List<RouteOption> parent = engine.planRoute("101", "142");
        List<RouteOption> platform = engine.planRoute("101S", "142N");

        assertThat(platform).hasSize(1);
        assertThat(platform.get(0).getTravelMinutes()).isEqualTo(parent.get(0).getTravelMinutes());
    }

    @Test
    void lToTimesSquare_transfersAtAReasonablePoint_notADetour() {
        List<RouteOption> options = engine.planRoute("L03", "127");

        assertThat(options).isNotEmpty();
        RouteOption best = options.get(0);
        assertThat(best.getTransfers()).isEqualTo(1);
        assertThat(best.getTravelMinutes()).isLessThan(30);
        // Every option must be sane: nothing like the old 82 min "via Livonia Av" ride
        assertThat(options).allMatch(o -> o.getTravelMinutes() < 45);
        assertThat(options).extracting(RouteOption::getTransferStop).doesNotContain("Livonia Av");
    }

    @Test
    void unionSquareTransfer_isOfferedBetweenLAndNQR() {
        // L03 (14 St-Union Sq, L) officially transfers to 635 and R20
        List<RouteOption> options = engine.planRoute("L03", "R16"); // Times Sq on N/Q/R/W

        assertThat(options).isNotEmpty();
        assertThat(options.get(0).getRouteId()).startsWith("L → ");
    }

    @Test
    void expressVariantsAreLabelledSubway() {
        List<RouteOption> options = engine.planRoute("701", "D43"); // Flushing-Main St → Coney Island

        assertThat(options).isNotEmpty();
        assertThat(options).allMatch(o -> !o.getMode().contains("BUS"));
    }

    @Test
    void transferOptions_oneBestPerRoutePair_sortedByScore() {
        List<RouteOption> options = engine.planRoute("101", "D43");

        assertThat(options).isNotEmpty().hasSizeLessThanOrEqualTo(5);
        assertThat(options).extracting(RouteOption::getRouteId).doesNotHaveDuplicates();
        assertThat(options).extracting(RouteOption::getScore).isSorted();
    }

    @Test
    void sameStationAndUnknownStops_yieldNothing() {
        assertThat(engine.planRoute("127", "127")).isEmpty();
        assertThat(engine.planRoute("127N", "127S")).isEmpty();
        assertThat(engine.planRoute("ZZZ", "142")).isEmpty();
    }

    @Test
    void planning_isFastEnoughForInteractiveUse() {
        long start = System.nanoTime();
        engine.planRoute("101", "D43");
        long ms = (System.nanoTime() - start) / 1_000_000;

        assertThat(ms).isLessThan(3000);
    }
}
