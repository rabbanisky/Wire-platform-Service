package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** App 2 unreachable: the wire is still saved, retried with backoff, and ends FAILED after the last attempt. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OutboxIT {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "uwt-it-" + UUID.randomUUID().toString().substring(0, 8));
        r.add("wire.uwt.verification.url", () -> "http://127.0.0.1:1");   // nothing listens here
        r.add("wire.uwt.verification.timeout", () -> "300ms");
        r.add("wire.uwt.outbox.max-attempts", () -> 3);
        r.add("wire.uwt.outbox.base-backoff", () -> "100ms");
        r.add("wire.uwt.outbox.poll-interval", () -> "200ms");
    }

    @LocalServerPort
    int port;
    @Autowired
    MongoDatabase db;
    @Autowired
    MeterRegistry registry;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    @AfterEach
    void drop() {
        db.drop();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> req(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
        b = body == null ? b.GET() : b.method(method, HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Map<String, Object> m = json.readValue(r.body(), Map.class);
        m.put("_status", r.statusCode());
        return m;
    }

    @Test
    void wireIsSavedRetriedAndFinallyFailed() throws Exception {
        String body = """
                {"transaction_id":"OUTBOX-1","customer_id":"C1001","trans_amount":2500,"currency":"CAD",
                 "location":{"city":"Calgary","country":"CA"},"timestamp":"2026-12-08T10:15:00-07:00"}""";
        Map<String, Object> created = req("POST", "/api/v1/wires", body);
        assertThat(created.get("_status")).isEqualTo(201);
        assertThat(created.get("status")).isEqualTo("PENDING_RETRY");
        assertThat(created.get("attempts")).isEqualTo(1);
        assertThat((String) created.get("last_error")).contains("verification unreachable");

        // same id again: no new wire, current state returned
        Map<String, Object> again = req("POST", "/api/v1/wires", body);
        assertThat(again.get("_status")).isEqualTo(200);

        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        Map<String, Object> w;
        do {
            Thread.sleep(300);
            w = req("GET", "/api/v1/wires/OUTBOX-1", null);
        } while (!"FAILED".equals(w.get("status")) && Instant.now().isBefore(deadline));
        assertThat(w.get("status")).isEqualTo("FAILED");
        assertThat(w.get("attempts")).isEqualTo(3);
        assertThat(registry.get("wire.completion").tag("outcome", "FAILED").timer().count()).isPositive();
    }

    @Test
    void theAgeOfAnUnfinishedWireIsMeasured() throws Exception {
        Instant accepted = Instant.now().minus(Duration.ofMinutes(10));
        db.getCollection("wire_transactions").insertOne(new Document("_id", "OLD-1").append("status", "PENDING_RETRY")
                .append("created_at", Date.from(accepted)).append("updated_at", Date.from(accepted))
                .append("next_attempt_at", Date.from(Instant.now().plus(Duration.ofDays(1)))));

        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (registry.get("wire.outbox.oldest.age").gauge().value() < 600 && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }
        assertThat(registry.get("wire.outbox.oldest.age").gauge().value()).isBetween(600.0, 700.0);
    }

    @Test
    void invalidWireIs400AndNothingIsSaved() throws Exception {
        Map<String, Object> r = req("POST", "/api/v1/wires", "{\"customer_id\":\"C1001\"}");
        assertThat(r.get("_status")).isEqualTo(400);
        assertThat(r.get("error")).isEqualTo("validation_error");
        assertThat(db.getCollection("wire_transactions").countDocuments()).isZero();
    }
}
