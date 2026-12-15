package com.wireplatform.verification;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.wireplatform.common.security.HmacSigner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** The dependency check is one signed lookup that does not show up as a business call. */
class ClearanceProbeTest {

    @Test
    void sendsOneSignedLookupAndCountsNothing() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seen.add(exchange.getRequestURI().getPath() + " signed="
                    + exchange.getRequestHeaders().containsKey(HmacSigner.HEADER_SIGNATURE_V2));
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            VerificationProperties props = new VerificationProperties("secret", BigDecimal.TEN, 30, 70, 22, 6, List.of(),
                    new VerificationProperties.Clearance("http://127.0.0.1:" + server.getAddress().getPort(),
                            Duration.ofSeconds(2), 2));
            ClearanceClient client = new ClearanceClient(RestClient.builder(), props, Clock.systemUTC(), registry);

            assertThat(client.probe()).isEqualTo(404);

            assertThat(seen).containsExactly("/api/v1/transactions/health-probe signed=true");
            assertThat(registry.getMeters()).isEmpty();
        } finally {
            server.stop(0);
        }
    }
}
