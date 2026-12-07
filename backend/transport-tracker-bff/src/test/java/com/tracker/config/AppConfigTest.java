package com.tracker.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AppConfigTest {

    @Test
    void defaults_areSensible() {
        AppConfig config = new AppConfig();

        assertThat(config.getDataSourceMode()).isEqualTo("LIVE");
        assertThat(config.getCache().getTtlSeconds()).isEqualTo(30);
        assertThat(config.getCache().getStaleTtlSeconds()).isEqualTo(300);
        assertThat(config.getCache().getMaxSize()).isEqualTo(1000);
        assertThat(config.getCors().getAllowedOrigins()).isEqualTo("http://localhost:3000");
        assertThat(config.getRateLimit().getRequestsPerMinute()).isEqualTo(60);
        assertThat(config.getTransitApi().getMta().getTimeoutSeconds()).isEqualTo(5);
    }

    @Test
    void settersUpdateValues() {
        AppConfig config = new AppConfig();
        config.setDataSourceMode("MOCK");
        config.getCache().setTtlSeconds(10);
        config.getTransitApi().getTransitLand().setBaseUrl("http://example");
        config.getTransitApi().getTransitLand().setApiKey("key");

        assertThat(config.getDataSourceMode()).isEqualTo("MOCK");
        assertThat(config.getCache().getTtlSeconds()).isEqualTo(10);
        assertThat(config.getTransitApi().getTransitLand().getBaseUrl()).isEqualTo("http://example");
        assertThat(config.getTransitApi().getTransitLand().getApiKey()).isEqualTo("key");
    }
}
