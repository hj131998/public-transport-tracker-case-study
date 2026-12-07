package com.tracker.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestLoggingFilterTest {

    private final RequestLoggingFilter filter = new RequestLoggingFilter();

    @Test
    void generatesTraceId_whenHeaderMissing() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);
        when(request.getHeader("X-Trace-Id")).thenReturn(null);
        when(request.getMethod()).thenReturn("GET");
        when(request.getRequestURI()).thenReturn("/api/v1/health");
        when(response.getStatus()).thenReturn(200);

        filter.doFilterInternal(request, response, chain);

        ArgumentCaptor<String> traceId = ArgumentCaptor.forClass(String.class);
        verify(response).setHeader(org.mockito.ArgumentMatchers.eq("X-Trace-Id"), traceId.capture());
        assertThat(traceId.getValue()).isNotBlank();
        verify(chain).doFilter(request, response);
    }

    @Test
    void preservesProvidedTraceId() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);
        when(request.getHeader("X-Trace-Id")).thenReturn("trace-123");
        when(request.getMethod()).thenReturn("POST");
        when(request.getRequestURI()).thenReturn("/api/v1/transit");
        when(response.getStatus()).thenReturn(201);

        filter.doFilterInternal(request, response, chain);

        verify(response).setHeader("X-Trace-Id", "trace-123");
        verify(chain).doFilter(request, response);
    }

    @Test
    void blankTraceId_isReplacedWithGenerated() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);
        when(request.getHeader("X-Trace-Id")).thenReturn("   ");
        when(request.getMethod()).thenReturn("GET");
        when(request.getRequestURI()).thenReturn("/api/v1/health");
        when(response.getStatus()).thenReturn(200);

        filter.doFilterInternal(request, response, chain);

        ArgumentCaptor<String> traceId = ArgumentCaptor.forClass(String.class);
        verify(response).setHeader(org.mockito.ArgumentMatchers.eq("X-Trace-Id"), traceId.capture());
        assertThat(traceId.getValue()).isNotBlank();
    }
}
