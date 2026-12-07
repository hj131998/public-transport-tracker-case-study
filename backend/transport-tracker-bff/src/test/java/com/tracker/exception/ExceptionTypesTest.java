package com.tracker.exception;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExceptionTypesTest {

    @Test
    void routeNotFound_formatsMessage() {
        RouteNotFoundException ex = new RouteNotFoundException("NYC", "L");
        assertThat(ex.getMessage()).isEqualTo("No route found for city=NYC routeId=L");
    }

    @Test
    void transitApiException_messageOnly() {
        TransitApiException ex = new TransitApiException("down");
        assertThat(ex.getMessage()).isEqualTo("down");
        assertThat(ex.getCause()).isNull();
    }

    @Test
    void transitApiException_messageAndCause() {
        Throwable cause = new IllegalStateException("root");
        TransitApiException ex = new TransitApiException("down", cause);
        assertThat(ex.getMessage()).isEqualTo("down");
        assertThat(ex.getCause()).isSameAs(cause);
    }
}
