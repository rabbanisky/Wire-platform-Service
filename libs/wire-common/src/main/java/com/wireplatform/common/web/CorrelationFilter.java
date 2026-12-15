package com.wireplatform.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/** Reads or creates X-Request-ID and the W3C trace id, puts them in the MDC and echoes X-Request-ID. */
public class CorrelationFilter extends OncePerRequestFilter {

    private static final Pattern TRACEPARENT = Pattern.compile("^00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$");
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = request.getHeader(Correlation.REQUEST_ID_HEADER);
        if (requestId == null || !SAFE_ID.matcher(requestId).matches()) {
            requestId = Correlation.newRequestId();
        }
        String traceparent = request.getHeader(Correlation.TRACEPARENT_HEADER);
        Matcher m = traceparent == null ? null : TRACEPARENT.matcher(traceparent);
        String traceId = m != null && m.matches() ? m.group(1) : Correlation.randomHex(16);
        MDC.put(Correlation.MDC_REQUEST_ID, requestId);
        MDC.put(Correlation.MDC_TRACE_ID, traceId);
        response.setHeader(Correlation.REQUEST_ID_HEADER, requestId);
        chain.doFilter(request, response);
        // Not in a finally block: if the request fails, the servlet container logs the error on this thread after
        // this filter returns, and that line must keep the ids. The next request on the thread replaces them.
        MDC.remove(Correlation.MDC_REQUEST_ID);
        MDC.remove(Correlation.MDC_TRACE_ID);
    }
}
