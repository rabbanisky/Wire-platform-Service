package com.wireplatform.uwt;

import com.wireplatform.common.security.HmacClientInterceptor;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Client for customer-verification (App 2). Submissions go to /internal/v1/transactions with an HMAC signature.
 * One attempt per call: retries are the outbox's job, so a slow App 2 never blocks the user for long.
 */
@Component
public class VerificationClient {

    public record Response(int statusCode, Map<String, Object> body) {
    }

    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    private final RestClient signed;
    private final RestClient plain;

    public VerificationClient(RestClient.Builder builder, UwtProperties props, Clock clock) {
        if (props.sharedSecret() == null || props.sharedSecret().isBlank()) {
            throw new IllegalStateException("wire.uwt.shared-secret (SHARED_SECRET) must be set");
        }
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(props.verification().timeout());
        rf.setReadTimeout(props.verification().timeout().multipliedBy(4)); // covers clearance's own retries
        this.plain = builder.clone().baseUrl(props.verification().url()).requestFactory(rf).build();
        this.signed = builder.clone().baseUrl(props.verification().url()).requestFactory(rf)
                .requestInterceptor(new HmacClientInterceptor(props.sharedSecret(), clock)).build();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public Response submit(Map<String, Object> wire) {
        try {
            return signed.post().uri("/internal/v1/transactions").contentType(MediaType.APPLICATION_JSON).body(wire)
                    .exchange((req, res) -> {
                        int code = res.getStatusCode().value();
                        Object body;
                        try {
                            body = res.bodyTo(Map.class);
                        } catch (RuntimeException e) {
                            body = null;
                        }
                        return new Response(code, body instanceof Map m ? m : Map.of());
                    });
        } catch (RestClientException e) {
            throw new Unavailable(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Dependency check: App 2's own readiness (its database and customer data), without reading any records. */
    public boolean ready() {
        try {
            return plain.get().uri("/actuator/health/readiness").retrieve().toBodilessEntity()
                    .getStatusCode().is2xxSuccessful();
        } catch (RestClientException e) {
            throw new Unavailable(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> customers() {
        try {
            return plain.get().uri("/api/v1/customers").retrieve().body(List.class);
        } catch (RestClientException e) {
            throw new Unavailable(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> scenarios() {
        try {
            return plain.get().uri("/api/v1/simulated-transactions").retrieve().body(List.class);
        } catch (RestClientException e) {
            throw new Unavailable(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
