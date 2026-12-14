package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The same transaction id means the same wire: identical content replays, different content is refused. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyIT {

    static final AppTwoStub APP_TWO = new AppTwoStub();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "uwt-idem-" + UUID.randomUUID().toString().substring(0, 8));
        r.add("wire.uwt.verification.url", APP_TWO::url);
    }

    @AfterAll
    static void stop() {
        APP_TWO.close();
    }

    @LocalServerPort
    int port;
    @Autowired
    MongoDatabase db;

    private HttpResponse<String> post(String amount) throws Exception {
        String body = """
                {"transaction_id":"SAME-1","customer_id":"C1001","trans_amount":%s,"currency":"CAD",
                 "location":{"city":"Calgary","country":"CA"},"timestamp":"2026-12-08T10:15:00-07:00"}""".formatted(amount);
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/wires"))
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sameIdWithDifferentContentIsAConflict() throws Exception {
        assertThat(post("100").statusCode()).isEqualTo(201);
        assertThat(post("100.00").statusCode()).isEqualTo(200);

        HttpResponse<String> changed = post("999");

        assertThat(changed.statusCode()).isEqualTo(409);
        assertThat(changed.body()).contains("transaction_id_conflict");
        assertThat(APP_TWO.calls.get()).isEqualTo(1);
        db.drop();
    }
}
