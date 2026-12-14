package com.wireplatform.clearance;

import static org.assertj.core.api.Assertions.assertThat;

import com.wireplatform.common.security.HmacSigner;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.mongodb.client.MongoDatabase;
import tools.jackson.databind.json.JsonMapper;

/** Runs against a real MongoDB replica set: MONGO_TEST_URI=mongodb://127.0.0.1:27027/?replicaSet=rs0 */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClearanceApiIT {

    static final String DB = "wire-clearance-it-" + UUID.randomUUID().toString().substring(0, 8);
    static final String SECRET = "it-secret";
    static MongoDatabase dropMe;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> DB);
        r.add("wire.clearance.shared-secret", () -> SECRET);
    }

    @LocalServerPort
    int port;
    @Autowired
    MongoDatabase db;

    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    @AfterAll
    static void cleanup() {
        if (dropMe != null) {
            dropMe.drop();
        }
    }

    private HttpResponse<String> post(String body, String secret) throws Exception {
        dropMe = db;
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/clear"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
        if (secret != null) {
            HmacSigner.headers(secret, bytes, Instant.now().getEpochSecond()).forEach(b::header);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String payload(String txnId, String cid, String amount) {
        return """
                {"transaction":{"transaction_id":"%s","customer_id":"%s","trans_amount":%s,"currency":"CAD",
                 "location":{"city":"Calgary","country":"CA"},"timestamp":"2026-12-08T10:00:00-07:00"},
                 "verification":{"decision":"APPROVE","risk_score":0,"reasons":[]},"verified_at":"2026-12-08T17:00:00Z"}
                """.formatted(txnId, cid, amount);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(String s) {
        return json.readValue(s, Map.class);
    }

    @Test
    void signedWireSettlesAndRetryIsIdempotent() throws Exception {
        var first = post(payload("IT-1", "C-1", "2500"), SECRET);
        assertThat(first.statusCode()).isEqualTo(200);
        var r1 = map(first.body());
        assertThat(r1.get("status")).isEqualTo("SETTLED");
        assertThat((String) r1.get("settlement_id")).startsWith("STL-");
        assertThat(r1.get("idempotent_replay")).isEqualTo(false);

        var r2 = map(post(payload("IT-1", "C-1", "2500"), SECRET).body());
        assertThat(r2.get("settlement_id")).isEqualTo(r1.get("settlement_id"));
        assertThat(r2.get("idempotent_replay")).isEqualTo(true);
    }

    @Test
    void unsignedOrWrongSecretIsRejected() throws Exception {
        assertThat(post(payload("IT-2", "C-2", "100"), null).statusCode()).isEqualTo(401);
        assertThat(post(payload("IT-2", "C-2", "100"), "wrong").statusCode()).isEqualTo(401);
    }

    @Test
    void malformedPayloadIs400() throws Exception {
        var r = post("{\"transaction\":{}}", SECRET);
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(map(r.body()).get("error")).isEqualTo("validation_error");
    }

    @Test
    void structuringAcrossThreeWires() throws Exception {
        assertThat(map(post(payload("IT-S1", "C-S", "9500"), SECRET).body()).get("status")).isEqualTo("SETTLED");
        assertThat(map(post(payload("IT-S2", "C-S", "9800"), SECRET).body()).get("status")).isEqualTo("SETTLED");
        var third = map(post(payload("IT-S3", "C-S", "9900"), SECRET).body());
        assertThat(third.get("status")).isEqualTo("REJECTED");
        assertThat(third.get("rejection_code")).isEqualTo("NO_STRUCTURING");
    }

    /** 12 concurrent 10,000 wires for one customer: exactly 10 may settle under the 100,000 cap. */
    @Test
    void concurrentWiresNeverExceedTheDailyCap() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(12);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String id = "IT-C" + i;
            results.add(pool.submit((Callable<String>) () -> (String) map(post(payload(id, "C-CAP", "10000"), SECRET).body()).get("status")));
        }
        long settled = 0;
        for (Future<String> f : results) {
            if ("SETTLED".equals(f.get())) {
                settled++;
            }
        }
        pool.shutdown();
        assertThat(settled).isEqualTo(10);
    }

    /** Unsigned requests with disguised paths must not reach the ledger. */
    @Test
    void disguisedPathsDoNotSkipTheSignatureCheck() throws Exception {
        for (String path : List.of("//api/v1/ledger", "/api;x/v1/ledger", "/%61pi/v1/ledger", "/./api/v1/ledger",
                "/x/../api/v1/ledger")) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET()
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).as(path + " -> " + r.body()).isNotEqualTo(200);
        }
    }

}
