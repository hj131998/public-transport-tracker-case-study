package com.tracker.client;

import com.tracker.model.Alert;
import com.tracker.model.RoutePlan;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.AlertType;
import com.tracker.model.enums.CrowdingLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MockDataProviderTest {

    private final MockDataProvider provider = new MockDataProvider();

    @Test
    void getMockVehicles_returnsThreeVehiclesWithVariedCrowding() {
        List<VehiclePosition> vehicles = provider.getMockVehicles("NYC", "L");

        assertThat(vehicles).hasSize(3);
        assertThat(vehicles).extracting(VehiclePosition::getVehicleId)
                .containsExactly("MOCK-V001", "MOCK-V002", "MOCK-V003");
        assertThat(vehicles).extracting(VehiclePosition::getCrowding)
                .containsExactly(CrowdingLevel.MEDIUM, CrowdingLevel.LOW, CrowdingLevel.HIGH);
    }

    @Test
    void getMockAlerts_returnsSingleDisruptionAlert() {
        List<Alert> alerts = provider.getMockAlerts();

        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).getType()).isEqualTo(AlertType.DISRUPTION);
        assertThat(alerts.get(0).getGeneratedAt()).isNotNull();
    }

    @Test
    void getMockRoutePlan_usesProvidedStopNames() {
        RoutePlan plan = provider.getMockRoutePlan("Home", "Work");

        assertThat(plan.getEstimatedMinutes()).isEqualTo(15);
        assertThat(plan.getPrimaryRoute().getRouteId()).isEqualTo("MOCK-R1");
        assertThat(plan.getPrimaryRoute().getStops().get(0).getName()).isEqualTo("Home");
        assertThat(plan.getPrimaryRoute().getStops().get(2).getName()).isEqualTo("Work");
        assertThat(plan.getAlternatives()).hasSize(1);
        assertThat(plan.getAlternatives().get(0).getRouteId()).isEqualTo("MOCK-R2");
    }
}
