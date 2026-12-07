package com.tracker.client.proto;

import com.tracker.controller.StopSearchController.StopResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StopNameResolverTest {

    private StopNameResolver resolver;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        resolver = new StopNameResolver();
        Map<String, String> names = (Map<String, String>) ReflectionTestUtils.getField(resolver, "stopNames");
        Map<String, double[]> coords = (Map<String, double[]>) ReflectionTestUtils.getField(resolver, "stopCoords");

        names.put("L06", "Union Sq - 14 St");
        names.put("A32", "W 4 St - Wash Sq");
        names.put("A32N", "W 4 St - Wash Sq North");
        names.put("B10", "Union Turnpike");
        coords.put("L06", new double[]{40.7359, -73.9911});
        coords.put("A32", new double[]{40.732, -74.000});
    }

    @Test
    void resolve_nullOrBlank_returnsUnknown() {
        assertThat(resolver.resolve(null)).isEqualTo("Unknown");
        assertThat(resolver.resolve("  ")).isEqualTo("Unknown");
    }

    @Test
    void resolve_exactMatch() {
        assertThat(resolver.resolve("L06")).isEqualTo("Union Sq - 14 St");
    }

    @Test
    void resolve_stripsDirectionSuffix() {
        // "L06N" not present; base "L06" is
        assertThat(resolver.resolve("L06N")).isEqualTo("Union Sq - 14 St");
    }

    @Test
    void resolve_unknownFallsBackToRawId() {
        assertThat(resolver.resolve("ZZZ")).isEqualTo("ZZZ");
    }

    @Test
    void getCoordinates_exactAndSuffixStripped() {
        assertThat(resolver.getCoordinates("L06")).containsExactly(40.7359, -73.9911);
        assertThat(resolver.getCoordinates("L06N")).containsExactly(40.7359, -73.9911);
        assertThat(resolver.getCoordinates("ZZ")).isNull();
    }

    @Test
    void getDirection_mapsSuffix() {
        assertThat(resolver.getDirection("L06N")).isEqualTo("Uptown / Bronx-bound");
        assertThat(resolver.getDirection("L06S")).isEqualTo("Downtown / Brooklyn-bound");
        assertThat(resolver.getDirection("L06")).isEmpty();
        assertThat(resolver.getDirection(null)).isEmpty();
        assertThat(resolver.getDirection("")).isEmpty();
    }

    @Test
    void getStopCount_reflectsLoadedNames() {
        assertThat(resolver.getStopCount()).isEqualTo(4);
    }

    @Test
    void searchStops_matchesByContainsAndRanksPrefixFirst() {
        List<StopResult> results = resolver.searchStops("UNION", 10);

        assertThat(results).extracting(StopResult::name)
                .contains("Union Sq - 14 St", "Union Turnpike");
        // "Union Turnpike" starts with query -> ranked before "Union Sq..." which also starts with it;
        // both are prefix matches, so shorter name wins
        assertThat(results.get(0).name()).isEqualTo("Union Turnpike");
    }

    @Test
    void searchStops_respectsLimit() {
        List<StopResult> results = resolver.searchStops("U", 1);
        assertThat(results).hasSize(1);
    }

    @Test
    void searchStops_noMatchReturnsEmpty() {
        assertThat(resolver.searchStops("NONEXISTENT", 10)).isEmpty();
    }
}
