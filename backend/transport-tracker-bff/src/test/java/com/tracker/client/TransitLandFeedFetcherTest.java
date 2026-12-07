package com.tracker.client;

import com.tracker.client.TransitLandFeedFetcher.AgencyAlert;
import com.tracker.client.proto.StopNameResolver;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.planner.RouteStopIndex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.netty.http.client.HttpClient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class TransitLandFeedFetcherTest {

    private TransitLandFeedFetcher fetcher;
    private StopNameResolver stopNameResolver;
    private RouteStopIndex routeStopIndex;

    @BeforeEach
    void setUp() {
        stopNameResolver = mock(StopNameResolver.class);
        routeStopIndex = mock(RouteStopIndex.class);
        ReactorClientHttpConnector connector = new ReactorClientHttpConnector(HttpClient.create());
        fetcher = new TransitLandFeedFetcher(
                connector, "http://localhost:1", "apikey", 1, 90, stopNameResolver, routeStopIndex,
                io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry.ofDefaults());
    }

    @SuppressWarnings("unchecked")
    private void seedVehicles(String city, Map<String, List<VehiclePosition>> index) {
        ConcurrentHashMap<String, Map<String, List<VehiclePosition>>> cityIndex =
                (ConcurrentHashMap<String, Map<String, List<VehiclePosition>>>)
                        ReflectionTestUtils.getField(fetcher, "cityVehicleIndex");
        cityIndex.put(city.toUpperCase(), index);
    }

    @SuppressWarnings("unchecked")
    private void seedAlerts(String city, Map<String, List<AgencyAlert>> index) {
        ConcurrentHashMap<String, Map<String, List<AgencyAlert>>> cityIndex =
                (ConcurrentHashMap<String, Map<String, List<AgencyAlert>>>)
                        ReflectionTestUtils.getField(fetcher, "cityAlertIndex");
        cityIndex.put(city.toUpperCase(), index);
    }

    @SuppressWarnings("unchecked")
    private void seedFetchTime(String city, Instant instant) {
        ConcurrentHashMap<String, Instant> times =
                (ConcurrentHashMap<String, Instant>) ReflectionTestUtils.getField(fetcher, "lastSuccessfulFetch");
        times.put(city.toUpperCase(), instant);
    }

    private VehiclePosition vp() {
        return VehiclePosition.builder().vehicleId("v").crowding(CrowdingLevel.LOW).build();
    }

    // ── supportsCity ──────────────────────────────────────────────────────

    @Test
    void supportsCity_knownCities() {
        assertThat(fetcher.supportsCity("NYC")).isTrue();
        assertThat(fetcher.supportsCity("chicago")).isTrue();
        assertThat(fetcher.supportsCity("UNKNOWN")).isFalse();
    }

    // ── getVehiclesForRoute ─────────────────────────────────────────────────

    @Test
    void getVehiclesForRoute_noCityIndex_returnsEmpty() {
        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).isEmpty();
    }

    @Test
    void getVehiclesForRoute_exactMatch() {
        List<VehiclePosition> vehicles = List.of(vp());
        seedVehicles("NYC", Map.of("L", vehicles));

        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).isEqualTo(vehicles);
    }

    @Test
    void getVehiclesForRoute_caseInsensitiveMatch() {
        List<VehiclePosition> vehicles = List.of(vp());
        seedVehicles("NYC", Map.of("L", vehicles));

        assertThat(fetcher.getVehiclesForRoute("NYC", "l")).isEqualTo(vehicles);
    }

    @Test
    void getVehiclesForRoute_prefixMatch() {
        List<VehiclePosition> vehicles = List.of(vp());
        seedVehicles("NYC", Map.of("M15", vehicles));

        // "M15+" should prefix-match "M15"
        assertThat(fetcher.getVehiclesForRoute("NYC", "M15+")).isEmpty();
        // "M15" prefix of "M15" via startsWith on the index key
        assertThat(fetcher.getVehiclesForRoute("NYC", "M1")).isEqualTo(vehicles);
    }

    @Test
    void getVehiclesForRoute_noMatch_returnsEmpty() {
        seedVehicles("NYC", Map.of("L", List.of(vp())));
        assertThat(fetcher.getVehiclesForRoute("NYC", "ZZZ")).isEmpty();
    }

    // ── getVehiclesForRouteExact (used by the route planner) ──────────────

    @Test
    void getVehiclesForRouteExact_doesNotPrefixMatchOtherRoutes() {
        seedVehicles("NYC", Map.of("B63", List.of(vp())));

        // Subway "B" must NOT pick up bus "B63"...
        assertThat(fetcher.getVehiclesForRouteExact("NYC", "B")).isEmpty();
        // ...whereas the search-oriented lookup intentionally still prefix-matches
        assertThat(fetcher.getVehiclesForRoute("NYC", "B")).hasSize(1);
    }

    @Test
    void getVehiclesForRouteExact_matchesExactAndCaseInsensitive() {
        List<VehiclePosition> vehicles = List.of(vp());
        seedVehicles("NYC", Map.of("B63", vehicles));

        assertThat(fetcher.getVehiclesForRouteExact("NYC", "B63")).isEqualTo(vehicles);
        assertThat(fetcher.getVehiclesForRouteExact("nyc", "b63")).isEqualTo(vehicles);
    }

    @Test
    void getVehiclesForRouteExact_handlesMissingCityAndNulls() {
        assertThat(fetcher.getVehiclesForRouteExact("NYC", "L")).isEmpty();
        assertThat(fetcher.getVehiclesForRouteExact(null, "L")).isEmpty();
        assertThat(fetcher.getVehiclesForRouteExact("NYC", null)).isEmpty();
    }

    // ── getAlertsForRoute ─────────────────────────────────────────────────

    @Test
    void getAlertsForRoute_noIndex_returnsEmpty() {
        assertThat(fetcher.getAlertsForRoute("NYC", "L")).isEmpty();
    }

    @Test
    void getAlertsForRoute_exactMatch() {
        AgencyAlert alert = new AgencyAlert("msg", "hdr", Instant.now());
        seedAlerts("NYC", Map.of("L", List.of(alert)));

        assertThat(fetcher.getAlertsForRoute("NYC", "L")).containsExactly(alert);
    }

    @Test
    void getAlertsForRoute_caseInsensitiveFallback() {
        AgencyAlert alert = new AgencyAlert("msg", "hdr", Instant.now());
        seedAlerts("NYC", Map.of("L", List.of(alert)));

        assertThat(fetcher.getAlertsForRoute("NYC", "l")).containsExactly(alert);
    }

    @Test
    void getAlertsForRoute_noMatch_returnsEmpty() {
        seedAlerts("NYC", Map.of("L", List.of(new AgencyAlert("m", "h", Instant.now()))));
        assertThat(fetcher.getAlertsForRoute("NYC", "ZZZ")).isEmpty();
    }

    // ── getAvailableRoutes ─────────────────────────────────────────────────

    @Test
    void getAvailableRoutes_returnsKeys() {
        seedVehicles("NYC", Map.of("L", List.of(vp()), "A", List.of(vp())));
        assertThat(fetcher.getAvailableRoutes("NYC")).containsExactlyInAnyOrder("L", "A");
    }

    @Test
    void getAvailableRoutes_noCity_returnsEmpty() {
        assertThat(fetcher.getAvailableRoutes("NYC")).isEmpty();
    }

    // ── hasFreshData ────────────────────────────────────────────────────────

    @Test
    void hasFreshData_recentFetch_isFresh() {
        seedFetchTime("NYC", Instant.now());
        assertThat(fetcher.hasFreshData("NYC")).isTrue();
    }

    @Test
    void hasFreshData_oldFetch_isStale() {
        seedFetchTime("NYC", Instant.now().minusSeconds(120));
        assertThat(fetcher.hasFreshData("NYC")).isFalse();
    }

    @Test
    void hasFreshData_neverFetched_isFalse() {
        assertThat(fetcher.hasFreshData("NYC")).isFalse();
    }

    // ── fetchOnDemand guards ─────────────────────────────────────────────────

    @Test
    void fetchOnDemand_unsupportedCity_isNoOp() {
        fetcher.fetchOnDemand("UNKNOWN");
        assertThat(fetcher.getVehiclesForRoute("UNKNOWN", "L")).isEmpty();
    }

    @Test
    void fetchOnDemand_alreadyFresh_isNoOp() {
        seedFetchTime("NYC", Instant.now());
        // Should return early due to hasFreshData — no exception despite unreachable base URL
        fetcher.fetchOnDemand("NYC");
        assertThat(fetcher.hasFreshData("NYC")).isTrue();
    }
}
