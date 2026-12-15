package com.wireplatform.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** Same response headers as the Python apps: no sniffing, no framing, strict CSP (UI loads only its own files). */
public class SecurityHeadersFilter extends OncePerRequestFilter {

    public static final String DEFAULT_CSP = "default-src 'self'; style-src 'self'; script-src 'self'; frame-ancestors 'none'";

    private final String csp;

    public SecurityHeadersFilter() {
        this(DEFAULT_CSP);
    }

    /** {@code csp} replaces the default policy, for a service whose page loads one more trusted origin. */
    public SecurityHeadersFilter(String csp) {
        this.csp = csp == null || csp.isBlank() ? DEFAULT_CSP : csp;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", csp);
        chain.doFilter(request, response);
    }
}
