package com.tracker.client.proto;

import com.tracker.controller.StopSearchController.StopResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the real CSV loader by running init() against the bundled
 * gtfs-static resources on the classpath.
 */
class StopNameResolverInitTest {

    private StopNameResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new StopNameResolver();
        resolver.init();
    }

    @Test
    void init_loadsManyStops() {
        assertThat(resolver.getStopCount()).isGreaterThan(100);
    }

    @Test
    void resolve_knownSubwayStop() {
        // "101" is Van Cortlandt Park-242 St in the bundled stops.txt
        assertThat(resolver.resolve("101")).contains("Van Cortlandt Park");
    }

    @Test
    void resolve_childPlatformFallsBackToParent() {
        // "101N" is a child platform; if not directly present, resolves to base "101"
        assertThat(resolver.resolve("101N")).contains("Van Cortlandt Park");
    }

    @Test
    void getCoordinates_returnsRealLatLon() {
        double[] coords = resolver.getCoordinates("101");
        assertThat(coords).isNotNull();
        assertThat(coords[0]).isBetween(40.0, 41.0);
        assertThat(coords[1]).isBetween(-74.5, -73.0);
    }

    @Test
    void searchStops_findsRealStations() {
        List<StopResult> results = resolver.searchStops("TIMES SQ", 5);
        assertThat(results).isNotEmpty();
        assertThat(results.size()).isLessThanOrEqualTo(5);
    }
}
