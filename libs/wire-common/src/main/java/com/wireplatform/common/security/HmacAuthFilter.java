package com.wireplatform.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects requests under the protected path prefixes unless they carry a valid HMAC signature over
 * the exact body bytes. The body is buffered so the controller can still read it.
 */
public class HmacAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(HmacAuthFilter.class);

    private final String secret;
    private final List<String> protectedPrefixes;
    private final Clock clock;
    private final boolean acceptLegacy;

    public HmacAuthFilter(String secret, List<String> protectedPrefixes, Clock clock) {
        this(secret, protectedPrefixes, clock, true);
    }

    /** @param acceptLegacy also accept the older signature, which is not bound to a method or path */
    public HmacAuthFilter(String secret, List<String> protectedPrefixes, Clock clock, boolean acceptLegacy) {
        this.acceptLegacy = acceptLegacy;
        this.secret = secret;
        this.protectedPrefixes = List.copyOf(protectedPrefixes);
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // protected if any reading of the path is: the router ignores ";..." segments and decodes, so must this
        String routed = normalise(request.getRequestURI());
        String servlet = request.getServletPath();
        return protectedPrefixes.stream().noneMatch(p -> routed.startsWith(p) || servlet.startsWith(p));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] body = request.getInputStream().readAllBytes();
        boolean ok = signed(request, body);
        if (!ok) {
            log.atWarn().addKeyValue("error_category", "authentication").addKeyValue("path", request.getRequestURI())
                    .addKeyValue("remote", request.getRemoteAddr()).log("auth_rejected");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(
                    "{\"error\":\"unauthorized\",\"message\":\"Missing or invalid request signature\"}");
            return;
        }
        chain.doFilter(new CachedBodyRequest(request, body), response);
    }

    private boolean signed(HttpServletRequest request, byte[] body) {
        String timestamp = request.getHeader(HmacSigner.HEADER_TIMESTAMP);
        long now = clock.instant().getEpochSecond();
        String v2 = request.getHeader(HmacSigner.HEADER_SIGNATURE_V2);
        if (v2 != null) {
            String query = request.getQueryString();
            String path = request.getRequestURI() + (query == null ? "" : "?" + query);
            return HmacSigner.verifyV2(secret, v2, timestamp, request.getMethod(), path, body, now,
                    HmacSigner.TOLERANCE_SECONDS);
        }
        return acceptLegacy && HmacSigner.verify(secret, request.getHeader(HmacSigner.HEADER_SIGNATURE), timestamp,
                body, now, HmacSigner.TOLERANCE_SECONDS);
    }

    private static String normalise(String uri) {
        String path = uri.replaceAll(";[^/]*", "");
        try {
            path = URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // malformed escape: keep it as written, the container rejects the request
        }
        return path.replaceAll("/{2,}", "/");
    }

    static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return in.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
