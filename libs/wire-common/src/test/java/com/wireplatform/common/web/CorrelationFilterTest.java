package com.wireplatform.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CorrelationFilterTest {

    private final CorrelationFilter filter = new CorrelationFilter();

    @AfterEach
    void clear() {
        MDC.clear();
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("X-Request-ID", "req-7");
        return r;
    }

    @Test
    void idsAreRemovedAfterASuccessfulRequest() throws Exception {
        filter.doFilter(request(), new MockHttpServletResponse(),
                (req, res) -> assertThat(MDC.get("request_id")).isEqualTo("req-7"));

        assertThat(MDC.get("request_id")).isNull();
        assertThat(MDC.get("trace_id")).isNull();
    }

    @Test
    void idsStayForTheContainersErrorLogWhenARequestFails() {
        assertThatThrownBy(() -> filter.doFilter(request(), new MockHttpServletResponse(), (req, res) -> {
            throw new ServletException("boom");
        })).isInstanceOf(ServletException.class);

        assertThat(MDC.get("request_id")).isEqualTo("req-7");
    }
}
