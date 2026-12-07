package com.tracker.service;

import com.tracker.client.MockDataProvider;
import com.tracker.client.TransitLandFeedFetcher;
import com.tracker.client.TransitLandFeedFetcher.AgencyAlert;
import com.tracker.model.Alert;
import com.tracker.model.RoutePlan;
import com.tracker.model.TransitResponse;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.AlertType;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.model.enums.DataSource;
import com.tracker.model.enums.Severity;
import com.tracker.model.enums.TransitMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;

import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TransitAggregatorServiceTest {

    @Mock private TransitDataService transitDataService;
    @Mock private AlertService alertService;
    @Mock private RoutePlannerService routePlannerService;
    @Mock private MockDataProvider mockDataProvider;
    @Mock private TransitLandFeedFetcher feedFetcher;

    @InjectMocks private TransitAggregatorService service;

    private final List<VehiclePosition> vehicles = List.of(vehicle(5, false, CrowdingLevel.LOW));

    private TransitDataService.FetchResult liveResult() {
        return new TransitDataService.FetchResult(vehicles, DataSource.LIVE, false, null);
    }

    private TransitDataService.FetchResult offlineResult() {
        return new TransitDataService.FetchResult(vehicles, DataSource.MOCK, true, "offline");
    }

    @Test
    void aggregate_online_combinesConditionalAndAgencyAlerts() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(liveResult());
        Alert conditional = Alert.builder().type(AlertType.DELAY).severity(Severity.HIGH).message("delay").build();
        when(alertService.evaluate(vehicles)).thenReturn(List.of(conditional));
        when(feedFetcher.getAlertsForRoute("NYC", "L"))
                .thenReturn(List.of(new AgencyAlert("track work", "header", Instant.now())));

        TransitResponse response = service.aggregate("NYC", "L", TransitMode.BUS);

        assertThat(response.getCity()).isEqualTo("NYC");
        assertThat(response.getRouteId()).isEqualTo("L");
        assertThat(response.getDataSource()).isEqualTo(DataSource.LIVE);
        assertThat(response.isOffline()).isFalse();
        assertThat(response.getVehicles()).isEqualTo(vehicles);
        assertThat(response.getAlerts())
                .extracting(Alert::getType)
                .containsExactly(AlertType.DELAY, AlertType.DISRUPTION);
        assertThat(response.getLinks()).containsKeys("self", "vehicles", "alerts", "alternatives");
    }

    @Test
    void aggregate_offline_usesMockAlerts() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(offlineResult());
        Alert mockAlert = Alert.builder().type(AlertType.DISRUPTION).severity(Severity.MEDIUM).message("mock").build();
        when(mockDataProvider.getMockAlerts()).thenReturn(List.of(mockAlert));

        TransitResponse response = service.aggregate("NYC", "L", TransitMode.BUS);

        assertThat(response.getAlerts()).containsExactly(mockAlert);
        verifyNoInteractions(alertService);
    }

    @Test
    void aggregate_overloadDefaultsToBus() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(liveResult());
        when(alertService.evaluate(vehicles)).thenReturn(List.of());
        when(feedFetcher.getAlertsForRoute("NYC", "L")).thenReturn(List.of());

        TransitResponse response = service.aggregate("NYC", "L");

        verify(transitDataService).fetchVehicles("NYC", "L", TransitMode.BUS);
        assertThat(response.getRoutePlan()).isNull();
    }

    @Test
    void getVehicles_returnsOnlyVehicles() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.SUBWAY)).thenReturn(liveResult());

        assertThat(service.getVehicles("NYC", "L", TransitMode.SUBWAY)).isEqualTo(vehicles);
    }

    @Test
    void getVehicles_overloadDefaultsToBus() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(liveResult());

        assertThat(service.getVehicles("NYC", "L")).isEqualTo(vehicles);
    }

    @Test
    void getAlerts_online_combinesSources() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(liveResult());
        when(alertService.evaluate(vehicles)).thenReturn(List.of(
                Alert.builder().type(AlertType.CROWDING).severity(Severity.MEDIUM).message("c").build()));
        when(feedFetcher.getAlertsForRoute("NYC", "L"))
                .thenReturn(List.of(new AgencyAlert("detour", "h", Instant.now())));

        List<Alert> alerts = service.getAlerts("NYC", "L", TransitMode.BUS);

        assertThat(alerts)
                .extracting(Alert::getType)
                .containsExactly(AlertType.CROWDING, AlertType.DISRUPTION);
    }

    @Test
    void getAlerts_offline_usesMock() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(offlineResult());
        when(mockDataProvider.getMockAlerts()).thenReturn(List.of());

        assertThat(service.getAlerts("NYC", "L", TransitMode.BUS)).isEmpty();
        verifyNoInteractions(alertService);
    }

    @Test
    void getAlerts_overloadDefaultsToBus() {
        when(transitDataService.fetchVehicles("NYC", "L", TransitMode.BUS)).thenReturn(offlineResult());
        when(mockDataProvider.getMockAlerts()).thenReturn(List.of());

        service.getAlerts("NYC", "L");

        verify(transitDataService).fetchVehicles("NYC", "L", TransitMode.BUS);
    }

    @Test
    void planRoute_online_delegatesToPlanner() {
        when(transitDataService.fetchVehicles("NYC", "A")).thenReturn(liveResult());
        RoutePlan planned = RoutePlan.builder().estimatedMinutes(22).build();
        when(routePlannerService.plan("A", "B", vehicles)).thenReturn(planned);

        assertThat(service.planRoute("NYC", "A", "B")).isSameAs(planned);
    }

    @Test
    void planRoute_offline_usesMockPlan() {
        when(transitDataService.fetchVehicles("NYC", "A")).thenReturn(offlineResult());
        RoutePlan mockPlan = RoutePlan.builder().estimatedMinutes(15).build();
        when(mockDataProvider.getMockRoutePlan("A", "B")).thenReturn(mockPlan);

        assertThat(service.planRoute("NYC", "A", "B")).isSameAs(mockPlan);
        verifyNoInteractions(routePlannerService);
    }
}
