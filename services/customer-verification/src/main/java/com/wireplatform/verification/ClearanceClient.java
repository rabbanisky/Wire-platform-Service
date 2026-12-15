package com.wireplatform.verification;

import com.wireplatform.common.security.HmacClientInterceptor;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * HTTP client for transaction-clearance (port of clearance_client.py). Calls are HMAC-signed, time-boxed and
 * retried with exponential backoff; retrying is safe because clearance is idempotent on transaction_id.
 */
@Component
public class ClearanceClient {

    private static final Logger log = LoggerFactory.getLogger(ClearanceClient.class);

    /** body is the JSON object, or {"items": [...]} when clearance returned an array (ledger). */
    public record Response(int statusCode, Map<String, Object> body) {
    }

    public static class ClearanceUnavailable extends RuntimeException {
        public ClearanceUnavailable(String message) {
            super(message);
        }
    }

    private final RestClient client;
    private final int retries;
    private final MeterRegistry registry;

    public ClearanceClient(RestClient.Builder builder, VerificationProperties props, Clock clock,
                           MeterRegistry registry) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(props.clearance().timeout());
        rf.setReadTimeout(props.clearance().timeout());
        this.client = builder.clone()
                .baseUrl(props.clearance().url())
                .requestFactory(rf)
                .requestInterceptor(new HmacClientInterceptor(props.sharedSecret(), clock))
                .build();
        this.retries = props.clearance().retries();
        this.registry = registry;
    }

    public Response clear(Object payload) {
        return call("/api/v1/clear", payload);
    }

    public Response ledger(int limit) {
        return call("/api/v1/ledger?limit=" + limit, null);
    }

    /**
     * Dependency check: one signed lookup of an id that does not exist. It proves that clearance is reachable, accepts
     * our signature and can read its database. One attempt, and not counted in {@code clearance.calls}.
     */
    public int probe() {
        return client.get().uri("/api/v1/transactions/health-probe")
                .exchange((req, res) -> res.getStatusCode().value());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Response call(String path, Object payload) {
        String metricPath = path.split("\\?")[0];
        String lastError = "unknown";
        for (int attempt = 0; attempt <= retries; attempt++) {
            String outcome = "error";
            try {
                RestClient.RequestHeadersSpec<?> spec = payload == null
                        ? client.get().uri(path)
                        : client.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(payload);
                Response r = spec.exchange((req, res) -> {
                    int code = res.getStatusCode().value();
                    Object body = code < 500 ? res.bodyTo(Object.class) : null;
                    Map<String, Object> map = body instanceof Map m ? m
                            : Map.of("items", body == null ? List.of() : body);
                    return new Response(code, map);
                });
                if (r.statusCode() < 500) {
                    outcome = r.statusCode() < 400 ? "ok" : "http_" + r.statusCode();
                    registry.counter("clearance.calls", "path", metricPath, "outcome", outcome).increment();
                    return r;
                }
                lastError = "clearance returned HTTP " + r.statusCode();
            } catch (RestClientException e) {
                lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            registry.counter("clearance.calls", "path", metricPath, "outcome", outcome).increment();
            log.atWarn().addKeyValue("error_category", "dependency").addKeyValue("attempt", attempt + 1)
                    .addKeyValue("error", lastError).log("clearance_call_failed");
            if (attempt < retries) {
                try {
                    Thread.sleep(200L * (1L << attempt));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new ClearanceUnavailable(lastError);
    }
}
