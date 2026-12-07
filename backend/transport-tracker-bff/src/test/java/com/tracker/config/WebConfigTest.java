package com.tracker.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

class WebConfigTest {

    @Test
    void addCorsMappings_registersApiMappingWithoutError() {
        AppConfig appConfig = new AppConfig();
        appConfig.getCors().setAllowedOrigins("http://localhost:3000");
        WebConfig webConfig = new WebConfig(appConfig);

        // Use a real CorsRegistry (concrete class) — the fluent varargs API is
        // awkward to mock, and this still exercises every statement in the method.
        CorsRegistry registry = new CorsRegistry();

        assertThatCode(() -> webConfig.addCorsMappings(registry)).doesNotThrowAnyException();
    }
}
