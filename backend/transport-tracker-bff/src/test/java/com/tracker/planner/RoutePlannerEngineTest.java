package com.tracker.planner;

import com.tracker.client.TransitLandFeedFetcher;
import com.tracker.client.proto.StopNameResolver;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RoutePlannerEngineTest {

    @Mock private RouteStopIndex routeStopIndex;
    @Mock private StopNameResolver stopNameResolver;
    @Mock private TransitLandFeedFetcher feedFetcher;

    @InjectMocks private RoutePlannerEngine engine;

    @Test
    void directRoute_isFoundAndScored() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("L"));
        when(routeStopIndex.getTravelTime("L", "O", "D")).thenReturn(10);
        when(stopNameResolver.resolve("O")).thenReturn("Origin");
        when(stopNameResolver.resolve("D")).thenReturn("Dest");
        when(stopNameResolver.getCoordinates(anyString())).thenReturn(new double[]{40.0, -73.0});
        when(feedFetcher.getVehiclesForRouteExact("NYC", "L")).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).hasSize(1);
        RouteOption direct = options.get(0);
        assertThat(direct.getType()).isEqualTo("DIRECT");
        assertThat(direct.getTransfers()).isZero();
        assertThat(direct.getRouteId()).isEqualTo("L");
        assertThat(direct.getMode()).isEqualTo("SUBWAY");
        assertThat(direct.getTravelMinutes()).isEqualTo(10);
        assertThat(direct.getScore()).isEqualTo(10); // 10 travel + 0 transfer + 0 delay + no disruption
    }

    @Test
    void directRoute_withLiveDelayAndDisruption_increasesScore() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("L"));
        when(routeStopIndex.getTravelTime("L", "O", "D")).thenReturn(10);
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(stopNameResolver.getCoordinates(anyString())).thenReturn(new double[]{40.0, -73.0});
        VehiclePosition disrupted = vehicle(6, true, CrowdingLevel.LOW);
        when(feedFetcher.getVehiclesForRouteExact("NYC", "L")).thenReturn(List.of(disrupted));

        List<RouteOption> options = engine.planRoute("O", "D");

        RouteOption direct = options.get(0);
        assertThat(direct.isDisrupted()).isTrue();
        assertThat(direct.getLiveDelayMinutes()).isEqualTo(6);
        // 10 travel + 0 transfer + 6 delay + 10 disruption penalty
        assertThat(direct.getScore()).isEqualTo(26);
    }

    @Test
    void directRoute_withNoScheduledTime_usesEstimateFromCoordinates() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("L"));
        when(routeStopIndex.getTravelTime("L", "O", "D")).thenReturn(-1); // no scheduled time
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(stopNameResolver.getCoordinates("O")).thenReturn(new double[]{40.0, -73.0});
        when(stopNameResolver.getCoordinates("D")).thenReturn(new double[]{40.1, -73.1});
        when(feedFetcher.getVehiclesForRouteExact("NYC", "L")).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options.get(0).getTravelMinutes()).isGreaterThan(0);
    }

    @Test
    void directRoute_withNullCoordinates_usesDefaultTravelTime() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("L"));
        when(routeStopIndex.getTravelTime("L", "O", "D")).thenReturn(-1);
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(stopNameResolver.getCoordinates(anyString())).thenReturn(null);
        when(feedFetcher.getVehiclesForRouteExact("NYC", "L")).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options.get(0).getTravelMinutes()).isEqualTo(15); // DEFAULT_TRAVEL_TIME
    }

    @Test
    void noCommonRoute_andNoTransfer_returnsEmpty() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        // L has no stops -> transfer search yields nothing
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of());
        lenient().when(feedFetcher.getVehiclesForRouteExact(anyString(), anyString())).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).isEmpty();
    }

    @Test
    void transferRoute_expandsViaNearbyStopsAndCoversModeDetection() {
        // origin on bus route "M15" (multi-char -> BUS), dest on subway "A" (single -> SUBWAY)
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("M15"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getStopsForRoute("M15")).thenReturn(List.of("T"));
        when(routeStopIndex.getRoutesForStop("T")).thenReturn(Set.of("M15"));
        // A nearby stop "N1" within 300m is served by subway "A" (reaches dest)
        when(routeStopIndex.getAllIndexedStopIds()).thenReturn(Set.of("T", "N1"));
        when(routeStopIndex.getRoutesForStop("N1")).thenReturn(Set.of("A"));
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(stopNameResolver.getCoordinates("T")).thenReturn(new double[]{40.7000, -73.9900});
        when(stopNameResolver.getCoordinates("N1")).thenReturn(new double[]{40.7001, -73.9901}); // ~15m away
        when(stopNameResolver.getCoordinates("O")).thenReturn(new double[]{40.70, -73.99});
        when(stopNameResolver.getCoordinates("D")).thenReturn(new double[]{40.80, -73.90});
        lenient().when(feedFetcher.getVehiclesForRouteExact(anyString(), anyString())).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).isNotEmpty();
        RouteOption transfer = options.get(0);
        assertThat(transfer.getType()).isEqualTo("TRANSFER");
        assertThat(transfer.getMode()).contains("BUS").contains("SUBWAY");
    }

    // ── Regression tests for the route-calculation bug fixes ─────────────────

    @Test
    void sameStation_returnsEmpty_includingPlatformVariants() {
        assertThat(engine.planRoute("127", "127")).isEmpty();
        assertThat(engine.planRoute("127N", "127S")).isEmpty();
    }

    @Test
    void blankOrNullStopIds_returnEmpty() {
        assertThat(engine.planRoute(null, "D")).isEmpty();
        assertThat(engine.planRoute("O", " ")).isEmpty();
    }

    @Test
    void liveDelay_usesExactRouteLookup_notPrefixMatchedBusData() {
        when(routeStopIndex.getRoutesForStop(anyString())).thenReturn(Set.of("B"));
        when(routeStopIndex.getTravelTime("B", "O", "D")).thenReturn(10);
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        VehiclePosition busB63 = vehicle(12, true, CrowdingLevel.LOW);
        // Only the exact lookup is wired up with bus data; a prefix lookup would (wrongly) see it
        when(feedFetcher.getVehiclesForRoute("NYC", "B")).thenReturn(List.of(busB63));
        when(feedFetcher.getVehiclesForRouteExact("NYC", "B")).thenReturn(List.of());

        RouteOption option = engine.planRoute("O", "D").get(0);

        assertThat(option.getLiveDelayMinutes()).isZero();
        assertThat(option.isDisrupted()).isFalse();
        verify(feedFetcher, never()).getVehiclesForRoute(anyString(), anyString());
    }

    @ParameterizedTest
    @CsvSource({"FX,SUBWAY", "6X,SUBWAY", "7X,SUBWAY", "GS,SUBWAY", "FS,SUBWAY", "SI,SUBWAY",
            "SIR,SUBWAY", "H,SUBWAY", "L,SUBWAY", "fx,SUBWAY", "M15,BUS", "Bx12,BUS", "Q58,BUS"})
    void detectMode_classifiesRouteIds(String routeId, String expectedMode) {
        assertThat((String) ReflectionTestUtils.invokeMethod(engine, "detectMode", routeId))
                .isEqualTo(expectedMode);
    }

    @Test
    void detectMode_nullOrEmpty_isTransit() {
        assertThat((String) ReflectionTestUtils.invokeMethod(engine, "detectMode", (Object) null)).isEqualTo("TRANSIT");
        assertThat((String) ReflectionTestUtils.invokeMethod(engine, "detectMode", "")).isEqualTo("TRANSIT");
    }

    @Test
    void transfer_usesOfficialTransfersFile_whenStopsAreNotNearby() {
        // Origin on L, destination on A. The L stop "T" officially connects to station "X"
        // (transfers.txt) which is far away geographically, so only the transfers table can find it.
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of("T"));
        when(routeStopIndex.getRoutesForStop("T")).thenReturn(Set.of("L"));
        when(routeStopIndex.getTransferStops("T")).thenReturn(Set.of("X"));
        when(routeStopIndex.getTransferMinutes("T", "X")).thenReturn(6);
        when(routeStopIndex.getRoutesForStop("X")).thenReturn(Set.of("A"));
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).hasSize(1);
        assertThat(options.get(0).getRouteId()).isEqualTo("L → A");
        // leg1 default 15 + official transfer 6 + leg2 default 15
        assertThat(options.get(0).getTravelMinutes()).isEqualTo(36);
    }

    @Test
    void transfer_prefersScheduledTimesOverGeographicEstimate() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of("T"));
        when(routeStopIndex.getRoutesForStop("T")).thenReturn(Set.of("L", "A"));
        when(routeStopIndex.getTravelTime("L", "O", "T")).thenReturn(7);
        when(routeStopIndex.getTravelTime("A", "T", "D")).thenReturn(9);
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");

        RouteOption option = engine.planRoute("O", "D").get(0);

        assertThat(option.getTravelMinutes()).isEqualTo(7 + 3 + 9); // default 3-minute transfer
    }

    @Test
    void transfer_keepsOnlyFastestTransferPointPerRoutePair() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of("SLOW", "FAST"));
        when(routeStopIndex.getRoutesForStop("SLOW")).thenReturn(Set.of("L", "A"));
        when(routeStopIndex.getRoutesForStop("FAST")).thenReturn(Set.of("L", "A"));
        when(routeStopIndex.getTravelTime("L", "O", "SLOW")).thenReturn(30);
        when(routeStopIndex.getTravelTime("L", "O", "FAST")).thenReturn(5);
        when(routeStopIndex.getTravelTime("A", "SLOW", "D")).thenReturn(10);
        when(routeStopIndex.getTravelTime("A", "FAST", "D")).thenReturn(10);
        when(stopNameResolver.resolve(anyString())).thenAnswer(inv -> inv.getArgument(0));

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).hasSize(1);
        assertThat(options.get(0).getTransferStop()).isEqualTo("FAST");
    }

    @Test
    void transfer_skipsStopsThatForceAHugeDetour() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of("FAR", "NEAR"));
        when(routeStopIndex.getRoutesForStop("FAR")).thenReturn(Set.of("L", "A"));
        when(routeStopIndex.getRoutesForStop("NEAR")).thenReturn(Set.of("L", "A"));
        when(stopNameResolver.resolve(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(stopNameResolver.getCoordinates("O")).thenReturn(new double[]{40.70, -73.99});
        when(stopNameResolver.getCoordinates("D")).thenReturn(new double[]{40.75, -73.99});   // ~5.5 km north
        when(stopNameResolver.getCoordinates("NEAR")).thenReturn(new double[]{40.72, -73.99}); // on the way
        when(stopNameResolver.getCoordinates("FAR")).thenReturn(new double[]{40.70, -73.80});  // ~16 km east

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).hasSize(1);
        assertThat(options.get(0).getTransferStop()).isEqualTo("NEAR");
    }

    @Test
    void nearbyStops_areNearestFirst_notFirstFiveFound() {
        // 8 decoy stops at ~100m, and the one that matters is the CLOSEST (~10m). The old code
        // kept the first 5 found in hash order, so the closest could be dropped.
        java.util.Set<String> indexed = new java.util.LinkedHashSet<>();
        for (int i = 0; i < 8; i++) {
            String id = "DECOY" + i;
            indexed.add(id);
            when(stopNameResolver.getCoordinates(id)).thenReturn(new double[]{40.7009, -73.9900});
            when(routeStopIndex.getRoutesForStop(id)).thenReturn(Set.of("L"));
        }
        indexed.add("T");
        indexed.add("CLOSE");
        when(routeStopIndex.getAllIndexedStopIds()).thenReturn(indexed);
        when(stopNameResolver.getCoordinates("T")).thenReturn(new double[]{40.7000, -73.9900});
        when(stopNameResolver.getCoordinates("CLOSE")).thenReturn(new double[]{40.70005, -73.9900});

        @SuppressWarnings("unchecked")
        List<String> nearby = (List<String>) ReflectionTestUtils.invokeMethod(engine, "findNearbyStops", "T");

        assertThat(nearby.get(0)).isEqualTo("CLOSE");
        assertThat(nearby).hasSize(9).doesNotContain("T");
    }

    @Test
    void nearbyStops_collapsePlatformsOfOneStationIntoOne() {
        when(routeStopIndex.getAllIndexedStopIds()).thenReturn(Set.of("T", "725", "725N", "725S"));
        when(stopNameResolver.getCoordinates("T")).thenReturn(new double[]{40.7000, -73.9900});
        for (String id : List.of("725", "725N", "725S")) {
            when(stopNameResolver.getCoordinates(id)).thenReturn(new double[]{40.7001, -73.9900});
        }

        @SuppressWarnings("unchecked")
        List<String> nearby = (List<String>) ReflectionTestUtils.invokeMethod(engine, "findNearbyStops", "T");

        assertThat(nearby).hasSize(1);
    }

    @Test
    void nearbyStops_withoutCoordinates_isEmpty() {
        when(stopNameResolver.getCoordinates("T")).thenReturn(null);

        @SuppressWarnings("unchecked")
        List<String> nearby = (List<String>) ReflectionTestUtils.invokeMethod(engine, "findNearbyStops", "T");

        assertThat(nearby).isEmpty();
    }

    @Test
    void transfer_notOfferedWhenSecondRouteIsAlreadyADirectOption() {
        // routeB (A) serves the origin too, so riding A end-to-end is a direct option - not a transfer
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L", "A"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getTravelTime("A", "O", "D")).thenReturn(8);
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of("T"));
        when(routeStopIndex.getRoutesForStop("T")).thenReturn(Set.of("L", "A"));

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).hasSize(1);
        assertThat(options.get(0).getType()).isEqualTo("DIRECT");
    }

    @Test
    void statenIslandRailway_detectedAsSubway() {
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("SIR"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("SIR"));
        when(routeStopIndex.getTravelTime("SIR", "O", "D")).thenReturn(10);
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(stopNameResolver.getCoordinates(anyString())).thenReturn(new double[]{40.0, -73.0});
        when(feedFetcher.getVehiclesForRouteExact("NYC", "SIR")).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options.get(0).getMode()).isEqualTo("SUBWAY");
    }

    @Test
    void transferRoute_isFoundWhenFewerThanThreeDirect() {
        // origin on L, dest on A, transfer at shared stop T which serves both L and A
        when(routeStopIndex.getRoutesForStop("O")).thenReturn(Set.of("L"));
        when(routeStopIndex.getRoutesForStop("D")).thenReturn(Set.of("A"));
        when(routeStopIndex.getStopsForRoute("L")).thenReturn(List.of("T"));
        when(routeStopIndex.getRoutesForStop("T")).thenReturn(Set.of("L", "A"));
        when(stopNameResolver.resolve(anyString())).thenReturn("Name");
        when(stopNameResolver.getCoordinates("T")).thenReturn(null); // no nearby expansion
        when(stopNameResolver.getCoordinates("O")).thenReturn(new double[]{40.0, -73.0});
        when(stopNameResolver.getCoordinates("D")).thenReturn(new double[]{40.0, -73.0});
        lenient().when(feedFetcher.getVehiclesForRouteExact(anyString(), anyString())).thenReturn(List.of());

        List<RouteOption> options = engine.planRoute("O", "D");

        assertThat(options).isNotEmpty();
        RouteOption transfer = options.get(0);
        assertThat(transfer.getType()).isEqualTo("TRANSFER");
        assertThat(transfer.getTransfers()).isEqualTo(1);
        assertThat(transfer.getRouteId()).contains("→");
    }
}
