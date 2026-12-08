package com.tracker.service;

import com.tracker.cache.CacheService;
import com.tracker.client.MockDataProvider;
import com.tracker.client.MtaApiClient;
import com.tracker.client.TransitLandFeedFetcher;
import com.tracker.config.AppConfig;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.model.enums.DataSource;
import com.tracker.model.enums.TransitMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TransitDataServiceTest {

    @Mock private MtaApiClient mtaApiClient;
    @Mock private TransitLandFeedFetcher feedFetcher;
    @Mock private CacheService cacheService;
    @Mock private MockDataProvider mockDataProvider;
    @Mock private AppConfig appConfig;

    @InjectMocks private TransitDataService service;

    private final List<VehiclePosition> liveVehicles = List.of(vehicle(2, false, CrowdingLevel.LOW));
    private final List<VehiclePosition> mockVehicles = List.of(vehicle(3, false, CrowdingLevel.MEDIUM));

    @BeforeEach
    void setUp() {
        lenient().when(mockDataProvider.getMockVehicles(anyString(), anyString())).thenReturn(mockVehicles);
    }

    // ── MOCK mode ──────────────────────────────────────────────────────────

    @Test
    void mockMode_alwaysServesMock_offlineTrue() {
        when(appConfig.getDataSourceMode()).thenReturn("MOCK");

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.MOCK);
        assertThat(result.offline()).isTrue();
        assertThat(result.vehicles()).isEqualTo(mockVehicles);
        verify(cacheService, never()).get(anyString(), any());
    }

    // ── CACHED mode ──────────────────────────────────────────────────────────

    @Test
    void cachedMode_hit_returnsCached() {
        when(appConfig.getDataSourceMode()).thenReturn("CACHED");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.CACHED);
        assertThat(result.offline()).isFalse();
        assertThat(result.vehicles()).isEqualTo(liveVehicles);
    }

    @Test
    void cachedMode_miss_fallsBackToMock() {
        when(appConfig.getDataSourceMode()).thenReturn("CACHED");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.MOCK);
        assertThat(result.offline()).isTrue();
    }

    // ── STALE mode ──────────────────────────────────────────────────────────

    @Test
    void staleMode_hit_returnsStaleWithWarning() {
        when(appConfig.getDataSourceMode()).thenReturn("STALE");
        when(cacheService.getStale(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.STALE);
        assertThat(result.warning()).contains("Stale mode");
    }

    @Test
    void staleMode_miss_fallsBackToMock() {
        when(appConfig.getDataSourceMode()).thenReturn("STALE");
        when(cacheService.getStale(anyString(), any())).thenReturn(Optional.empty());

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.MOCK);
    }

    // ── LIVE mode ──────────────────────────────────────────────────────────

    @Test
    void liveMode_cacheHit_returnsCached() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.CACHED);
        verify(feedFetcher, never()).getVehiclesForRoute(anyString(), anyString());
    }

    @Test
    void liveMode_busMode_fetchesFromTransitLand_cachesAndReturnsLive() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(feedFetcher.hasFreshData("NYC")).thenReturn(true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(liveVehicles);

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.LIVE);
        assertThat(result.vehicles()).isEqualTo(liveVehicles);
        verify(cacheService).put(anyString(), any());
        verify(feedFetcher, never()).fetchOnDemand(anyString());
    }

    @Test
    void liveMode_busMode_staleData_triggersOnDemandFetch() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        // not fresh before the on-demand fetch, fresh after it succeeded
        when(feedFetcher.hasFreshData("NYC")).thenReturn(false, true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(liveVehicles);

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.LIVE);
        verify(feedFetcher).fetchOnDemand("NYC");
    }

    @Test
    void liveMode_busFeedStillNotFreshAfterOnDemandFetch_servesStaleNotLive() {
        // The on-demand fetch failed, so the fetcher still reports no fresh data, but its index
        // still holds an old snapshot. That snapshot must not be presented (and cached) as LIVE.
        List<VehiclePosition> oldSnapshot = List.of(vehicle(0, false, CrowdingLevel.LOW));
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(feedFetcher.hasFreshData("NYC")).thenReturn(false);
        when(feedFetcher.getVehiclesForRoute("NYC", "M15")).thenReturn(oldSnapshot);
        when(cacheService.getStale(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "M15", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.STALE);
        assertThat(result.warning()).contains("outdated");
        verify(cacheService, never()).put(anyString(), any());
    }

    @Test
    void liveMode_subwayMode_fetchesFromMta() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(mtaApiClient.fetchVehicles("NYC", "L")).thenReturn(liveVehicles);

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.SUBWAY);

        assertThat(result.dataSource()).isEqualTo(DataSource.LIVE);
        verify(mtaApiClient).fetchVehicles("NYC", "L");
    }

    @Test
    void liveMode_emptyResult_fallsThroughToStaleCache() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(feedFetcher.hasFreshData("NYC")).thenReturn(true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(List.of());
        when(cacheService.getStale(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.STALE);
        assertThat(result.warning()).contains("live feed unavailable");
    }

    @Test
    void liveMode_fetchThrows_fallsThroughToStaleCache() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(feedFetcher.hasFreshData("NYC")).thenReturn(true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenThrow(new RuntimeException("boom"));
        when(cacheService.getStale(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.STALE);
    }

    @Test
    void liveMode_allSourcesExhausted_servesMock() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(feedFetcher.hasFreshData("NYC")).thenReturn(true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(List.of());
        when(cacheService.getStale(anyString(), any())).thenReturn(Optional.empty());

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.MOCK);
        assertThat(result.offline()).isTrue();
    }

    @Test
    void unknownMode_defaultsToLive() {
        when(appConfig.getDataSourceMode()).thenReturn("WHATEVER");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.of(liveVehicles));

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L", TransitMode.BUS);

        assertThat(result.dataSource()).isEqualTo(DataSource.CACHED);
    }

    @Test
    void overload_defaultsToBusMode() {
        when(appConfig.getDataSourceMode()).thenReturn("LIVE");
        when(cacheService.get(anyString(), any())).thenReturn(Optional.empty());
        when(feedFetcher.hasFreshData("NYC")).thenReturn(true);
        when(feedFetcher.getVehiclesForRoute("NYC", "L")).thenReturn(liveVehicles);

        TransitDataService.FetchResult result = service.fetchVehicles("NYC", "L");

        assertThat(result.dataSource()).isEqualTo(DataSource.LIVE);
        verify(feedFetcher).getVehiclesForRoute("NYC", "L");
    }
}
