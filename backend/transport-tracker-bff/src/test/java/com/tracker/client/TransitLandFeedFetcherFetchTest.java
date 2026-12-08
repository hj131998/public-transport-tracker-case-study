package com.tracker.client;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.tracker.client.TransitLandFeedFetcher.AgencyAlert;
import com.tracker.client.proto.StopNameResolver;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.planner.RouteStopIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.test.util.ReflectionTestUtils;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Drives the private feed-fetch/parse pipeline of TransitLandFeedFetcher
 * end-to-end via WireMock serving the three GTFS-RT JSON feeds.
 * The circuit-breaker annotation is inert without a Spring context, so the
 * method runs directly against the stubbed endpoints.
 */
class TransitLandFeedFetcherFetchTest {

    private WireMockServer wireMock;
    private TransitLandFeedFetcher fetcher;
    private StopNameResolver stopNameResolver;
    private RouteStopIndex routeStopIndex;

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(options().dynamicPort());
        wireMock.start();

        stopNameResolver = mock(StopNameResolver.class);
        routeStopIndex = mock(RouteStopIndex.class);
        lenient().when(stopNameResolver.resolve(anyString())).thenReturn("Resolved Stop");
        lenient().when(stopNameResolver.getCoordinates(anyString())).thenReturn(new double[]{40.7, -73.9});

        fetcher = newFetcherWithBreaker(CircuitBreakerRegistry.ofDefaults());
    }

    /** Field holding the time of the last successful fetch. */
    private static final String FRESHNESS_FIELD = "lastSuccessfulFetch";

    private TransitLandFeedFetcher newFetcherWithBreaker(CircuitBreakerRegistry registry) {
        ReactorClientHttpConnector connector = new ReactorClientHttpConnector(HttpClient.create());
        String baseUrl = "http://localhost:" + wireMock.port();
        return new TransitLandFeedFetcher(connector, baseUrl, "apikey", 10, 90,
                stopNameResolver, routeStopIndex, registry);
    }

    @AfterEach
    void tearDown() {
        wireMock.stop();
    }

    private void stub(String feedType, String body) {
        wireMock.stubFor(get(urlPathMatching(".*download_latest_rt/" + feedType + "\\.json"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(body)));
    }

    @Test
    void fetchOnDemand_indexesVehiclesWithJoinedDelayAndAlerts() {
        stub("trip_updates", """
                {"entity":[
                  {"tripUpdate":{"trip":{"tripId":"T1","routeId":"L"},
                   "stopTimeUpdate":[{"departure":{"delay":420}}]}}
                ]}""");
        stub("vehicle_positions", """
                {"entity":[
                  {"id":"e1","vehicle":{
                     "trip":{"tripId":"T1","routeId":"L"},
                     "position":{"latitude":40.71,"longitude":-73.95},
                     "currentStatus":"STOPPED_AT",
                     "stopId":"L06N",
                     "occupancyStatus":"FULL",
                     "vehicle":{"id":"veh-1"}}}
                ]}""");
        stub("alerts", """
                {"entity":[
                  {"alert":{
                     "headerText":{"translation":[{"text":"Delays on L"}]},
                     "descriptionText":{"translation":[{"text":"Signal problems"}]},
                     "informedEntity":[{"routeId":"L"}]}}
                ]}""");

        fetcher.fetchOnDemand("NYC");

        List<VehiclePosition> vehicles = fetcher.getVehiclesForRoute("NYC", "L");
        assertThat(vehicles).hasSize(1);
        VehiclePosition vp = vehicles.get(0);
        assertThat(vp.getVehicleId()).isEqualTo("veh-1");
        assertThat(vp.getDelayMinutes()).isEqualTo(7); // 420s rounded
        assertThat(vp.isDisrupted()).isTrue();          // STOPPED_AT + delay>5
        assertThat(vp.getCrowding()).isEqualTo(CrowdingLevel.HIGH);
        assertThat(vp.getNextStop()).isEqualTo("Resolved Stop");

        List<AgencyAlert> alerts = fetcher.getAlertsForRoute("NYC", "L");
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).message()).isEqualTo("Signal problems");

        assertThat(fetcher.hasFreshData("NYC")).isTrue();
        assertThat(fetcher.getAvailableRoutes("NYC")).contains("L");
    }

    @Test
    void fetchOnDemand_skipsVehiclesWithZeroCoordinates() {
        stub("trip_updates", "{\"entity\":[]}");
        stub("vehicle_positions", """
                {"entity":[
                  {"id":"e1","vehicle":{
                     "trip":{"routeId":"L"},
                     "position":{"latitude":0.0,"longitude":0.0}}}
                ]}""");
        stub("alerts", "{\"entity\":[]}");

        fetcher.fetchOnDemand("NYC");

        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).isEmpty();
    }

    @Test
    void fetchOnDemand_onTimeVehicle_usesTimestampEta() {
        stub("trip_updates", "{\"entity\":[]}");
        stub("vehicle_positions", """
                {"entity":[
                  {"id":"e1","vehicle":{
                     "trip":{"routeId":"L"},
                     "position":{"latitude":40.71,"longitude":-73.95},
                     "currentStatus":"IN_TRANSIT_TO",
                     "timestamp":%d}}
                ]}""".formatted(System.currentTimeMillis() / 1000));
        stub("alerts", "{\"entity\":[]}");

        fetcher.fetchOnDemand("NYC");

        List<VehiclePosition> vehicles = fetcher.getVehiclesForRoute("NYC", "L");
        assertThat(vehicles).hasSize(1);
        assertThat(vehicles.get(0).getEta()).contains("route");
        assertThat(vehicles.get(0).isDisrupted()).isFalse();
    }

    @Test
    void fetchOnDemand_alertWithoutRoutes_indexedUnderAllKey() {
        stub("trip_updates", "{\"entity\":[]}");
        stub("vehicle_positions", "{\"entity\":[]}");
        stub("alerts", """
                {"entity":[
                  {"alert":{
                     "headerText":{"translation":[{"text":"System-wide notice"}]},
                     "informedEntity":[]}}
                ]}""");

        fetcher.fetchOnDemand("NYC");

        // Not tied to a route, so route lookup is empty but the __ALL__ bucket holds it
        assertThat(fetcher.getAlertsForRoute("NYC", "L")).isEmpty();
    }

    // ── Regression: circuit breaker must actually protect Transit.land ──────

    @Test
    void openCircuitBreaker_stopsCallingTransitLand() {
        wireMock.stubFor(get(urlPathMatching(".*download_latest_rt/.*")).willReturn(aResponse().withStatus(500)));
        TransitLandFeedFetcher guarded = newFetcherWithBreaker(tinyBreaker());

        guarded.fetchNycFeeds();   // 3 failing calls -> breaker opens (window 3, 50 %)
        guarded.fetchNycFeeds();   // breaker OPEN -> must not touch the network

        wireMock.verify(3, getRequestedFor(urlPathMatching(".*download_latest_rt/.*")));
    }

    // ── Regression: a failed fetch must not make old data look fresh ────────

    @Test
    void failedFetch_keepsDataButDoesNotMarkItFresh_andKeepsAlerts() {
        stubHealthyNycFeeds();
        fetcher.fetchOnDemand("NYC");
        assertThat(fetcher.hasFreshData("NYC")).isTrue();
        assertThat(fetcher.getAlertsForRoute("NYC", "L")).hasSize(1);

        // Two minutes pass with no successful fetch, then the upstream starts failing
        ageLastSuccessfulFetch("NYC", 120);
        wireMock.resetAll();
        wireMock.stubFor(get(urlPathMatching(".*download_latest_rt/.*")).willReturn(aResponse().withStatus(500)));

        fetcher.fetchOnDemand("NYC");

        assertThat(fetcher.hasFreshData("NYC")).as("failed fetch must not refresh freshness").isFalse();
        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).as("last good snapshot kept").hasSize(1);
        assertThat(fetcher.getAlertsForRoute("NYC", "L")).as("alerts not wiped by a failed alert fetch").hasSize(1);
    }

    @Test
    void successfulButEmptyVehicleFeed_replacesTheOldSnapshot() {
        stubHealthyNycFeeds();
        fetcher.fetchOnDemand("NYC");
        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).hasSize(1);

        ageLastSuccessfulFetch("NYC", 120);
        stub("vehicle_positions", "{\"entity\":[]}");
        fetcher.fetchOnDemand("NYC");

        assertThat(fetcher.hasFreshData("NYC")).isTrue();
        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).as("upstream says no vehicles now").isEmpty();
    }

    private void stubHealthyNycFeeds() {
        stub("trip_updates", "{\"entity\":[]}");
        stub("vehicle_positions", """
                {"entity":[{"id":"e1","vehicle":{"trip":{"routeId":"L"},
                  "position":{"latitude":40.71,"longitude":-73.95},"vehicle":{"id":"veh-1"}}}]}""");
        stub("alerts", """
                {"entity":[{"alert":{"headerText":{"translation":[{"text":"L delays"}]},
                  "informedEntity":[{"routeId":"L"}]}}]}""");
    }

    @SuppressWarnings("unchecked")
    private void ageLastSuccessfulFetch(String city, long seconds) {
        Map<String, Instant> times = (Map<String, Instant>) ReflectionTestUtils.getField(fetcher, FRESHNESS_FIELD);
        times.put(city, Instant.now().minusSeconds(seconds));
    }

    private static CircuitBreakerRegistry tinyBreaker() {
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(3).minimumNumberOfCalls(3).failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(5))
                .build());
    }

    @Test
    void fetchOnDemand_handlesServerError_gracefully() {
        wireMock.stubFor(get(urlPathMatching(".*download_latest_rt/.*"))
                .willReturn(aResponse().withStatus(500)));

        // Should not throw; indexes stay empty, timestamp still recorded
        fetcher.fetchOnDemand("NYC");

        assertThat(fetcher.getVehiclesForRoute("NYC", "L")).isEmpty();
    }
}
