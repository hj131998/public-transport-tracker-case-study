package com.tracker.service;

import com.tracker.model.Alert;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.AlertType;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.model.enums.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;

class AlertServiceTest {

    private final AlertService service = new AlertService();

    @Test
    void emptyVehicleList_producesNoAlerts() {
        assertThat(service.evaluate(List.of())).isEmpty();
    }

    @Test
    void delayAtBoundary_doesNotFire() {
        // SIGNIFICANT_DELAY_MINUTES = 15, rule is strictly > 15
        List<Alert> alerts = service.evaluate(List.of(vehicle(15, false, CrowdingLevel.LOW)));
        assertThat(alerts).isEmpty();
    }

    @Test
    void delayAboveThreshold_firesHighDelayAlert() {
        List<Alert> alerts = service.evaluate(List.of(vehicle(16, false, CrowdingLevel.LOW)));
        assertThat(alerts).hasSize(1);
        Alert alert = alerts.get(0);
        assertThat(alert.getType()).isEqualTo(AlertType.DELAY);
        assertThat(alert.getSeverity()).isEqualTo(Severity.HIGH);
        assertThat(alert.getMessage()).contains("delays");
    }

    @Test
    void disruptedVehicle_firesDisruptionAlert() {
        List<Alert> alerts = service.evaluate(List.of(vehicle(0, true, CrowdingLevel.LOW)));
        assertThat(alerts)
                .extracting(Alert::getType)
                .containsExactly(AlertType.DISRUPTION);
        assertThat(alerts.get(0).getSeverity()).isEqualTo(Severity.HIGH);
    }

    @Test
    void highCrowding_firesMediumCrowdingAlert() {
        List<Alert> alerts = service.evaluate(List.of(vehicle(0, false, CrowdingLevel.HIGH)));
        assertThat(alerts)
                .extracting(Alert::getType)
                .containsExactly(AlertType.CROWDING);
        assertThat(alerts.get(0).getSeverity()).isEqualTo(Severity.MEDIUM);
    }

    @Test
    void allConditions_fireAllThreeAlerts() {
        VehiclePosition bad = vehicle(30, true, CrowdingLevel.HIGH);
        List<Alert> alerts = service.evaluate(List.of(bad));
        assertThat(alerts)
                .extracting(Alert::getType)
                .containsExactlyInAnyOrder(AlertType.DELAY, AlertType.DISRUPTION, AlertType.CROWDING);
    }

    @Test
    void weatherOverload_withFlagFalse_addsNoWeatherAlert() {
        List<Alert> alerts = service.evaluate(List.of(vehicle(0, false, CrowdingLevel.LOW)), false);
        assertThat(alerts).isEmpty();
    }

    @Test
    void weatherOverload_withFlagTrue_addsWeatherAlert() {
        List<Alert> alerts = service.evaluate(List.of(vehicle(0, false, CrowdingLevel.LOW)), true);
        assertThat(alerts)
                .extracting(Alert::getType)
                .containsExactly(AlertType.WEATHER);
        assertThat(alerts.get(0).getSeverity()).isEqualTo(Severity.MEDIUM);
    }

    @Test
    void weatherOverload_preservesConditionalAlerts() {
        List<Alert> alerts = service.evaluate(List.of(vehicle(20, false, CrowdingLevel.LOW)), true);
        assertThat(alerts)
                .extracting(Alert::getType)
                .containsExactlyInAnyOrder(AlertType.DELAY, AlertType.WEATHER);
    }
}
