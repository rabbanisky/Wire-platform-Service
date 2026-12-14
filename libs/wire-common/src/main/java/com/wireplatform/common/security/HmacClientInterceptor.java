package com.wireplatform.common.security;

import java.io.IOException;
import java.time.Clock;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/** Signs every outgoing request body; a retry re-enters the interceptor and gets a fresh timestamp. */
public class HmacClientInterceptor implements ClientHttpRequestInterceptor {

    private final String secret;
    private final Clock clock;

    public HmacClientInterceptor(String secret, Clock clock) {
        this.secret = secret;
        this.clock = clock;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        String query = request.getURI().getRawQuery();
        String path = request.getURI().getRawPath() + (query == null ? "" : "?" + query);
        HmacSigner.headers(secret, request.getMethod().name(), path, body, clock.instant().getEpochSecond())
                .forEach((k, v) -> request.getHeaders().set(k, v));
        return execution.execute(request, body);
    }
}
