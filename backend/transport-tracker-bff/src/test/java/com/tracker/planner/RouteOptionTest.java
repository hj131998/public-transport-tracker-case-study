package com.tracker.planner;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RouteOptionTest {

    @Test
    void gettersAndSetters() {
        RouteOption option = new RouteOption();
        option.setType("DIRECT");
        option.setTransfers(0);
        option.setRouteId("L");
        option.setRouteName("L Train");
        option.setMode("SUBWAY");
        option.setOriginStop("A");
        option.setDestStop("B");
        option.setTransferStop(null);
        option.setOriginLat(1.0);
        option.setOriginLon(2.0);
        option.setDestLat(3.0);
        option.setDestLon(4.0);
        option.setTransferLat(5.0);
        option.setTransferLon(6.0);
        option.setTravelMinutes(10);
        option.setLiveDelayMinutes(2);
        option.setDisrupted(true);
        option.setScore(14);

        assertThat(option.getType()).isEqualTo("DIRECT");
        assertThat(option.getTransfers()).isZero();
        assertThat(option.getRouteId()).isEqualTo("L");
        assertThat(option.getMode()).isEqualTo("SUBWAY");
        assertThat(option.getOriginLat()).isEqualTo(1.0);
        assertThat(option.getDestLon()).isEqualTo(4.0);
        assertThat(option.getTravelMinutes()).isEqualTo(10);
        assertThat(option.isDisrupted()).isTrue();
        assertThat(option.getScore()).isEqualTo(14);
    }

    @Test
    void equalsAndHashCode() {
        RouteOption a = new RouteOption();
        a.setRouteId("L");
        RouteOption b = new RouteOption();
        b.setRouteId("L");

        assertThat(a).isEqualTo(b);
        assertThat(a.hashCode()).isEqualTo(b.hashCode());
        assertThat(a.toString()).contains("L");
    }
}
