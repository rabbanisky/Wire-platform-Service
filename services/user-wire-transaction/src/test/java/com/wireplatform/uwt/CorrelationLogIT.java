package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The caller's request id and trace id appear on the log lines written while serving the request. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class CorrelationLogIT {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "uwt-log-" + UUID.randomUUID().toString().substring(0, 8));
        r.add("wire.uwt.verification.url", () -> "http://127.0.0.1:1");
    }

    @LocalServerPort
    int port;
    @Autowired
    MongoDatabase db;

    @Test
    void requestAndTraceIdsAreLogged(CapturedOutput output) throws Exception {
        String body = """
                {"transaction_id":"LOG-1","customer_id":"C1001","trans_amount":5,
                 "location":{"country":"CA"},"timestamp":"2026-12-08T10:15:00-07:00"}""";
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/wires"))
                        .header("Content-Type", "application/json").header("X-Request-ID", "req-check-42")
                        .header("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(output.getOut().lines().filter(l -> l.contains("wire_received")))
                .isNotEmpty()
                .allSatisfy(l -> assertThat(l)
                        .contains("req-check-42", "0123456789abcdef0123456789abcdef")
                        .contains("\"severity\":\"INFO\"", "\"message\":\"wire_received\"",
                                "\"service\":\"user-wire-transaction\"", "\"transaction_id\":\"LOG-1\"")
                        .doesNotContain("amount"));
        db.drop();
    }
}
