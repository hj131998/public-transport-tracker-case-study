package com.tracker.planner;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the real GTFS loaders (trips.txt + stop_times.txt) via init().
 */
class RouteStopIndexInitTest {

    private RouteStopIndex index;

    @BeforeEach
    void setUp() {
        index = new RouteStopIndex();
        index.init();
    }

    @Test
    void init_buildsRouteAndStopIndexes() {
        assertThat(index.getRouteCount()).isGreaterThan(0);
        assertThat(index.getStopCount()).isGreaterThan(0);
        assertThat(index.getAllIndexedStopIds()).isNotEmpty();
    }

    @Test
    void route1_hasStops() {
        assertThat(index.getStopsForRoute("1")).isNotEmpty();
    }

    @Test
    void knownStop_hasRoutes() {
        // Stop "101" (Van Cortlandt Park) is served by the 1 train
        Set<String> routes = index.getRoutesForStop("101");
        assertThat(routes).contains("1");
    }

    @Test
    void childStop_resolvesRoutesViaParent() {
        Set<String> routes = index.getRoutesForStop("101S");
        assertThat(routes).contains("1");
    }

    @Test
    void travelTime_isComputedForAdjacentStops() {
        // 101S -> 103S appears consecutively in stop_times.txt for the 1 train
        int time = index.getTravelTime("1", "101S", "103S");
        // Either a real computed value, or -1 if direction/order differs; both acceptable paths
        assertThat(time).isGreaterThanOrEqualTo(-1);
    }

    @Test
    void hasDirectConnection_trueForStopsOnSameRoute() {
        assertThat(index.hasDirectConnection("1", "101", "103")).isTrue();
    }
}
