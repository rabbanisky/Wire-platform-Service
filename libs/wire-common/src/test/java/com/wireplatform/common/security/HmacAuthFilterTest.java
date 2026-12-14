package com.wireplatform.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** A signature is good for one method and path only. */
class HmacAuthFilterTest {

    private static final byte[] BODY = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
    private final Clock clock = Clock.systemUTC();

    /** Signs a request as the services do, then presents those headers on the given method and path. */
    private int status(String signedMethod, String signedUrl, String method, String path, String query) throws Exception {
        MockClientHttpRequest out = new MockClientHttpRequest(HttpMethod.valueOf(signedMethod), "http://svc" + signedUrl);
        new HmacClientInterceptor("s3cret", clock).intercept(out, BODY, (r, b) -> new MockClientHttpResponse());

        MockHttpServletRequest in = new MockHttpServletRequest(method, path);
        in.setQueryString(query);
        in.setContent(BODY);
        out.getHeaders().forEach((name, values) -> values.forEach(v -> in.addHeader(name, v)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        new HmacAuthFilter("s3cret", List.of("/api/"), clock).doFilter(in, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void acceptedOnTheSignedRequest() throws Exception {
        assertThat(status("POST", "/api/v1/clear", "POST", "/api/v1/clear", null)).isEqualTo(200);
        assertThat(status("GET", "/api/v1/ledger?limit=1", "GET", "/api/v1/ledger", "limit=1")).isEqualTo(200);
    }

    @Test
    void rejectedOnAnotherPathMethodOrQuery() throws Exception {
        assertThat(status("POST", "/api/v1/clear", "POST", "/api/v1/other", null)).isEqualTo(401);
        assertThat(status("POST", "/api/v1/clear", "PUT", "/api/v1/clear", null)).isEqualTo(401);
        assertThat(status("GET", "/api/v1/ledger?limit=1", "GET", "/api/v1/ledger", "limit=200")).isEqualTo(401);
    }

    @Test
    void noServiceFallsBackToAKnownSecret() throws Exception {
        for (String service : List.of("user-wire-transaction", "customer-verification", "transaction-clearance")) {
            Path yml = Path.of("..", "..", "services", service, "src", "main", "resources", "application.yml");
            assertThat(Files.readString(yml)).as(service).doesNotContain("local-dev-secret");
        }
    }
}
