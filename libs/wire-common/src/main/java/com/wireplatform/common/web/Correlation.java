package com.wireplatform.common.web;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.MDC;

/** Request correlation ids, kept in the logging MDC for the current request thread. */
public final class Correlation {

    public static final String REQUEST_ID_HEADER = "X-Request-ID";
    public static final String TRACEPARENT_HEADER = "traceparent";
    public static final String MDC_REQUEST_ID = "request_id";
    public static final String MDC_TRACE_ID = "trace_id";
    static final String MDC_TRACEPARENT = "traceparent";

    private static final SecureRandom RANDOM = new SecureRandom();

    private Correlation() {
    }

    public static String requestId() {
        return MDC.get(MDC_REQUEST_ID);
    }

    public static String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** W3C traceparent for an outgoing call: keep the caller's trace id, new span id. */
    public static String outgoingTraceparent() {
        String traceId = MDC.get(MDC_TRACE_ID);
        if (traceId == null) {
            traceId = randomHex(16);
        }
        return "00-" + traceId + "-" + randomHex(8) + "-01";
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
