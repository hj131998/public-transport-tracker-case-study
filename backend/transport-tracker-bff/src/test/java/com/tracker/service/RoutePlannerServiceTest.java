package com.tracker.service;

import com.tracker.model.Route;
import com.tracker.model.RoutePlan;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;

class RoutePlannerServiceTest {

    private final RoutePlannerService service = new RoutePlannerService();

    @Test
    void emptyVehicles_usesBaseJourneyTimeAndTwoAlternatives() {
        RoutePlan plan = service.plan("A", "B", List.of());

        assertThat(plan.getEstimatedMinutes()).isEqualTo(15);
        assertThat(plan.getPrimaryRoute().getRouteId()).isEqualTo("R-PRIMARY");
        assertThat(plan.getPrimaryRoute().isHasDisruption()).isFalse();
        assertThat(plan.getAlternatives())
                .extracting(Route::getRouteId)
                .containsExactly("R-ALT-1", "R-ALT-2");
    }

    @Test
    void primaryRoute_hasOriginMidpointDestinationStops() {
        RoutePlan plan = service.plan("Origin", "Dest", List.of());
        Route primary = plan.getPrimaryRoute();

        assertThat(primary.getStops()).hasSize(3);
        assertThat(primary.getStops().get(0).getName()).isEqualTo("Origin");
        assertThat(primary.getStops().get(1).getName()).isEqualTo("Transfer Point");
        assertThat(primary.getStops().get(2).getName()).isEqualTo("Dest");
    }

    @Test
    void disruptedVehicle_marksPrimaryDisruptedAndAddsThirdAlternative() {
        List<VehiclePosition> vehicles = List.of(vehicle(0, true, CrowdingLevel.LOW));

        RoutePlan plan = service.plan("A", "B", vehicles);

        assertThat(plan.getPrimaryRoute().isHasDisruption()).isTrue();
        assertThat(plan.getAlternatives())
                .extracting(Route::getRouteId)
                .containsExactly("R-ALT-1", "R-ALT-2", "R-ALT-3");
    }

    @Test
    void averageDelay_increasesEstimatedTime() {
        // avg delay = 10 -> 15 + ceil(10 * 0.5) = 15 + 5 = 20
        List<VehiclePosition> vehicles = List.of(
                vehicle(8, false, CrowdingLevel.LOW),
                vehicle(12, false, CrowdingLevel.LOW));

        RoutePlan plan = service.plan("A", "B", vehicles);

        assertThat(plan.getEstimatedMinutes()).isEqualTo(20);
    }

    @Test
    void smallAverageDelay_roundsUpWithCeiling() {
        // avg delay = 3 -> 15 + ceil(3 * 0.5=1.5) = 15 + 2 = 17
        List<VehiclePosition> vehicles = List.of(vehicle(3, false, CrowdingLevel.LOW));

        RoutePlan plan = service.plan("A", "B", vehicles);

        assertThat(plan.getEstimatedMinutes()).isEqualTo(17);
    }
}
