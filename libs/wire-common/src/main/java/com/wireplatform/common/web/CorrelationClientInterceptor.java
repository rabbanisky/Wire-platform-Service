package com.wireplatform.common.web;

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/** Forwards X-Request-ID and a traceparent on every outgoing call, so logs correlate across services. */
public class CorrelationClientInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        String requestId = Correlation.requestId();
        request.getHeaders().set(Correlation.REQUEST_ID_HEADER,
                requestId != null ? requestId : Correlation.newRequestId());
        request.getHeaders().set(Correlation.TRACEPARENT_HEADER, Correlation.outgoingTraceparent());
        return execution.execute(request, body);
    }
}
