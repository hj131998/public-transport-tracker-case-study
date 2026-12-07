package com.tracker.model;

import com.tracker.model.enums.AlertType;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.model.enums.DataSource;
import com.tracker.model.enums.Severity;
import com.tracker.model.enums.TransitMode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ModelTest {

    @Test
    void vehiclePosition_builderAndAccessors() {
        VehiclePosition vp = VehiclePosition.builder()
                .vehicleId("V1").lat(1.0).lon(2.0)
                .nextStop("Stop").eta("5 min")
                .crowding(CrowdingLevel.HIGH)
                .delayMinutes(4).disrupted(true)
                .nextStopLat(3.0).nextStopLon(4.0)
                .build();

        assertThat(vp.getVehicleId()).isEqualTo("V1");
        assertThat(vp.getLat()).isEqualTo(1.0);
        assertThat(vp.getLon()).isEqualTo(2.0);
        assertThat(vp.getCrowding()).isEqualTo(CrowdingLevel.HIGH);
        assertThat(vp.isDisrupted()).isTrue();
        assertThat(vp.getNextStopLat()).isEqualTo(3.0);
        assertThat(vp).isEqualTo(VehiclePosition.builder()
                .vehicleId("V1").lat(1.0).lon(2.0).nextStop("Stop").eta("5 min")
                .crowding(CrowdingLevel.HIGH).delayMinutes(4).disrupted(true)
                .nextStopLat(3.0).nextStopLon(4.0).build());
    }

    @Test
    void alert_defaultGeneratedAtIsSet() {
        Alert alert = Alert.builder()
                .type(AlertType.DELAY).severity(Severity.HIGH).message("m").build();

        assertThat(alert.getGeneratedAt()).isNotNull();
        assertThat(alert.getType()).isEqualTo(AlertType.DELAY);
    }

    @Test
    void alert_explicitGeneratedAt() {
        Instant now = Instant.now();
        Alert alert = Alert.builder()
                .type(AlertType.WEATHER).severity(Severity.MEDIUM).message("m").generatedAt(now).build();

        assertThat(alert.getGeneratedAt()).isEqualTo(now);
    }

    @Test
    void stop_builder() {
        Stop stop = Stop.builder().stopId("S1").name("Union Sq").lat(40.7).lon(-73.9).eta("2 min").build();

        assertThat(stop.getStopId()).isEqualTo("S1");
        assertThat(stop.getName()).isEqualTo("Union Sq");
    }

    @Test
    void route_singularStops() {
        Route route = Route.builder()
                .routeId("R1")
                .stop(Stop.builder().stopId("S1").name("A").build())
                .stop(Stop.builder().stopId("S2").name("B").build())
                .durationMinutes(12).hasDisruption(true).build();

        assertThat(route.getStops()).hasSize(2);
        assertThat(route.isHasDisruption()).isTrue();
        assertThat(route.getDurationMinutes()).isEqualTo(12);
    }

    @Test
    void routePlan_singularAlternatives() {
        RoutePlan plan = RoutePlan.builder()
                .primaryRoute(Route.builder().routeId("P").build())
                .alternative(Route.builder().routeId("A1").build())
                .estimatedMinutes(20).build();

        assertThat(plan.getPrimaryRoute().getRouteId()).isEqualTo("P");
        assertThat(plan.getAlternatives()).hasSize(1);
        assertThat(plan.getEstimatedMinutes()).isEqualTo(20);
    }

    @Test
    void transitResponse_withLinksAndSingulars() {
        TransitResponse response = TransitResponse.builder()
                .city("NYC").routeId("L").dataSource(DataSource.LIVE)
                .cacheAgeSeconds(5).offline(false).warning(null)
                .vehicle(VehiclePosition.builder().vehicleId("V1").build())
                .alert(Alert.builder().type(AlertType.DELAY).severity(Severity.HIGH).message("m").build())
                .links(Map.of("self", TransitResponse.HateoasLink.builder().href("/x").build()))
                .build();

        assertThat(response.getCity()).isEqualTo("NYC");
        assertThat(response.getVehicles()).hasSize(1);
        assertThat(response.getAlerts()).hasSize(1);
        assertThat(response.getLinks().get("self").getHref()).isEqualTo("/x");
    }

    @Test
    void enums_haveExpectedValues() {
        assertThat(TransitMode.valueOf("BUS")).isEqualTo(TransitMode.BUS);
        assertThat(DataSource.values()).containsExactly(
                DataSource.LIVE, DataSource.CACHED, DataSource.STALE, DataSource.MOCK);
        assertThat(AlertType.values()).hasSize(4);
        assertThat(Severity.valueOf("HIGH")).isEqualTo(Severity.HIGH);
        assertThat(CrowdingLevel.valueOf("MEDIUM")).isEqualTo(CrowdingLevel.MEDIUM);
    }
}
