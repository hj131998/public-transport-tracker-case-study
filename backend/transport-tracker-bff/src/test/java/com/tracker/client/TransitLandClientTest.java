package com.tracker.client;

import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TransitLandClientTest {

    @Mock private TransitLandFeedFetcher feedFetcher;
    @InjectMocks private TransitLandClient client;

    @Test
    void supports_delegatesToFetcher() {
        when(feedFetcher.supportsCity("NYC")).thenReturn(true);
        assertThat(client.supports("NYC")).isTrue();
    }

    @Test
    void fetchVehicles_freshData_doesNotTriggerFetch() {
        List<VehiclePosition> vehicles = List.of(vehicle(1, false, CrowdingLevel.LOW));
        when(feedFetcher.hasFreshData("NYC")).thenReturn(true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(vehicles);

        assertThat(client.fetchVehicles("NYC", "L")).isEqualTo(vehicles);
        verify(feedFetcher, never()).fetchOnDemand("NYC");
    }

    @Test
    void fetchVehicles_staleData_triggersOnDemandFetch() {
        when(feedFetcher.hasFreshData("NYC")).thenReturn(false);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(List.of());

        assertThat(client.fetchVehicles("NYC", "L")).isEmpty();
        verify(feedFetcher).fetchOnDemand("NYC");
    }
}
