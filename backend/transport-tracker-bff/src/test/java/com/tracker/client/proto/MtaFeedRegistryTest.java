package com.tracker.client.proto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class MtaFeedRegistryTest {

    private final MtaFeedRegistry registry = new MtaFeedRegistry();

    @ParameterizedTest
    @CsvSource({
            "1,gtfs,1",
            "7,gtfs,1",
            "S,gtfs,1",
            "A,gtfs-ace,16",
            "E,gtfs-ace,16",
            "B,gtfs-bdfm,21",
            "M,gtfs-bdfm,21",
            "N,gtfs-nqrw,26",
            "W,gtfs-nqrw,26",
            "L,gtfs-l,31",
            "G,gtfs-g,36",
            "J,gtfs-jz,51",
            "Z,gtfs-jz,51",
            "SIR,gtfs-si,71"
    })
    void mapsRouteToFeedNameAndId(String route, String expectedFeedName, int expectedFeedId) {
        assertThat(registry.getFeedName(route)).isEqualTo(expectedFeedName);
        assertThat(registry.getFeedId(route)).isEqualTo(expectedFeedId);
        assertThat(registry.getFeedPath(route)).isEqualTo("nyct%2F" + expectedFeedName);
    }

    @Test
    void routeLookupIsCaseInsensitive() {
        assertThat(registry.getFeedName("l")).isEqualTo("gtfs-l");
        assertThat(registry.getFeedId("a")).isEqualTo(16);
        assertThat(registry.isSubwayRoute("sir")).isTrue();
    }

    @Test
    void unknownRoute_defaultsToFeedOne() {
        assertThat(registry.getFeedName("M15")).isEqualTo("gtfs");
        assertThat(registry.getFeedId("M15")).isEqualTo(1);
        assertThat(registry.getFeedPath("M15")).isEqualTo("nyct%2Fgtfs");
    }

    @Test
    void isSubwayRoute_falseForBusRoute() {
        assertThat(registry.isSubwayRoute("M15")).isFalse();
        assertThat(registry.isSubwayRoute("B63")).isFalse();
    }

    @Test
    void isSubwayRoute_trueForKnownSubwayRoutes() {
        assertThat(registry.isSubwayRoute("L")).isTrue();
        assertThat(registry.isSubwayRoute("6")).isTrue();
    }
}
