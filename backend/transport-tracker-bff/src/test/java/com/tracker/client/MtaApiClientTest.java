package com.tracker.client;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.tracker.client.proto.GtfsRealtimeParser;
import com.tracker.client.proto.MtaFeedRegistry;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import reactor.netty.http.client.HttpClient;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static com.tracker.support.TestFixtures.vehicle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MtaApiClientTest {

    private WireMockServer wireMock;
    private GtfsRealtimeParser parser;
    private MtaFeedRegistry feedRegistry;
    private MtaApiClient client;

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(options().dynamicPort());
        wireMock.start();

        parser = mock(GtfsRealtimeParser.class);
        feedRegistry = new MtaFeedRegistry();

        ReactorClientHttpConnector connector = new ReactorClientHttpConnector(HttpClient.create());
        String baseUrl = "http://localhost:" + wireMock.port();
        client = new MtaApiClient(connector, baseUrl, 5, feedRegistry, parser);
    }

    @AfterEach
    void tearDown() {
        wireMock.stop();
    }

    @Test
    void supports_onlyNyc() {
        assertThat(client.supports("NYC")).isTrue();
        assertThat(client.supports("nyc")).isTrue();
        assertThat(client.supports("CHICAGO")).isFalse();
    }

    @Test
    void nonSubwayRoute_shortCircuitsWithoutNetworkOrParsing() {
        List<VehiclePosition> result = client.fetchVehicles("NYC", "M15");

        assertThat(result).isEmpty();
        verifyNoInteractions(parser);
    }

    @Test
    void subwayRoute_tripUpdateParseReturnsVehicles() {
        wireMock.stubFor(get(urlMatching(".*gtfs-l.*"))
                .willReturn(aResponse().withStatus(200).withBody(new byte[]{1, 2, 3})));
        List<VehiclePosition> parsed = List.of(vehicle(2, false, CrowdingLevel.LOW));
        when(parser.parseFromTripUpdates(any(), eq("L"))).thenReturn(parsed);

        List<VehiclePosition> result = client.fetchVehicles("NYC", "L");

        assertThat(result).isEqualTo(parsed);
    }

    @Test
    void subwayRoute_emptyTripUpdates_fallsBackToVehiclePositionParse() {
        wireMock.stubFor(get(urlMatching(".*gtfs-l.*"))
                .willReturn(aResponse().withStatus(200).withBody(new byte[]{1, 2, 3})));
        List<VehiclePosition> fallback = List.of(vehicle(0, false, CrowdingLevel.LOW));
        when(parser.parseFromTripUpdates(any(), eq("L"))).thenReturn(List.of());
        when(parser.parse(any(), eq("L"))).thenReturn(fallback);

        List<VehiclePosition> result = client.fetchVehicles("NYC", "L");

        assertThat(result).isEqualTo(fallback);
        verify(parser).parse(any(), eq("L"));
    }

    @Test
    void httpError_isWrappedInRuntimeException() {
        wireMock.stubFor(any(urlMatching(".*gtfs-l.*"))
                .willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(() -> client.fetchVehicles("NYC", "L"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("MTA API returned");
    }
}
