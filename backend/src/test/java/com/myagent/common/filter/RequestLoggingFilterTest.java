package com.myagent.common.filter;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RequestLoggingFilterTest {

    @Test
    void bypassesLivenessRequestsWithoutWrappingOrLogging() throws Exception {
        RequestLoggingFilter filter = new RequestLoggingFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health/liveness");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<ServletRequest> forwardedRequest = new AtomicReference<>();
        AtomicReference<ServletResponse> forwardedResponse = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            forwardedRequest.set(req);
            forwardedResponse.set(res);
            res.getWriter().write("{\"status\":\"UP\"}");
        });

        assertThat(forwardedRequest.get()).isSameAs(request);
        assertThat(forwardedResponse.get()).isSameAs(response);
        assertThat(response.getContentAsString()).isEqualTo("{\"status\":\"UP\"}");
    }

    @Test
    void keepsWrappingOtherRequestsForRequestLogging() throws Exception {
        RequestLoggingFilter filter = new RequestLoggingFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/status");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<ServletRequest> forwardedRequest = new AtomicReference<>();
        AtomicReference<ServletResponse> forwardedResponse = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            forwardedRequest.set(req);
            forwardedResponse.set(res);
        });

        assertThat(forwardedRequest.get()).isInstanceOf(ContentCachingRequestWrapper.class);
        assertThat(forwardedResponse.get()).isInstanceOf(ContentCachingResponseWrapper.class);
    }
}
