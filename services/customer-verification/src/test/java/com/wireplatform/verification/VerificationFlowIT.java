package com.wireplatform.verification;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClients;
import com.wireplatform.clearance.ClearanceApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Both App 2 services wired together (port of tests/test_integration.py): verification here, clearance started
 * in the same JVM, signed HTTP between them, real MongoDB (MONGO_TEST_URI) with throwaway databases.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class VerificationFlowIT {

    static final String SUFFIX = UUID.randomUUID().toString().substring(0, 8);
    static final String SECRET = "flow-secret";
    static ConfigurableApplicationContext clearance;

    static synchronized String clearanceUrl() {
        if (clearance == null) {
            clearance = new SpringApplicationBuilder(ClearanceApplication.class).run(
                    "--server.port=0",
                    "--spring.application.name=transaction-clearance",
                    "--management.endpoint.health.group.readiness.include=readinessState,mongo",
                    "--management.endpoint.health.group.dependencies.include=mongo",
                    "--wire.mongo.uri=" + System.getenv("MONGO_TEST_URI"),
                    "--wire.mongo.database=wire-clearance-it-" + SUFFIX,
                    "--wire.clearance.shared-secret=" + SECRET,
                    "--wire.clearance.hard-limit=50000",
                    "--wire.clearance.max-upstream-risk=30",
                    "--wire.clearance.daily-cap=100000",
                    "--wire.clearance.structuring-low=8000",
                    "--wire.clearance.structuring-high=9999.99",
                    "--wire.clearance.structuring-count=3",
                    "--wire.clearance.window-seconds=86400");
        }
        return "http://localhost:" + clearance.getEnvironment().getProperty("local.server.port");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "wire-verification-it-" + SUFFIX);
        r.add("wire.verification.shared-secret", () -> SECRET);
        r.add("wire.verification.clearance.retries", () -> 0);
        r.add("wire.verification.clearance.url", VerificationFlowIT::clearanceUrl);
    }

    @AfterAll
    static void cleanup() {
        try (var c = MongoClients.create(System.getenv("MONGO_TEST_URI"))) {
            c.getDatabase("wire-verification-it-" + SUFFIX).drop();
            c.getDatabase("wire-clearance-it-" + SUFFIX).drop();
        }
        if (clearance != null) {
            clearance.close();
        }
    }

    @LocalServerPort
    int port;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    @SuppressWarnings("unchecked")
    private Map<String, Object> call(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        b = body == null ? b.GET() : b.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Object parsed = json.readValue(r.body(), Object.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_status", r.statusCode());
        if (parsed instanceof Map<?, ?> m) {
            out.putAll((Map<String, Object>) m);
        } else {
            out.put("_items", parsed);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> submit(String tid) throws Exception {
        List<Map<String, Object>> sims = (List<Map<String, Object>>) call("GET", "/api/v1/simulated-transactions", null).get("_items");
        Map<String, Object> t = new LinkedHashMap<>(sims.stream().filter(s -> tid.equals(s.get("transaction_id"))).findFirst().orElseThrow());
        t.remove("scenario");
        return call("POST", "/api/v1/transactions", t);
    }

    @Test
    @Order(1)
    @SuppressWarnings("unchecked")
    void everySimulatedScenarioGetsTheExpectedOutcome() throws Exception {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("T-0001", "SETTLED");
        expected.put("T-0002", "SETTLED");
        expected.put("T-0003", "HELD_FOR_REVIEW");
        expected.put("T-0004", "DECLINED");
        expected.put("T-0005", "DECLINED");
        expected.put("T-0006", "SETTLED");
        expected.put("T-0007", "SETTLED");
        expected.put("T-0008", "REJECTED");
        expected.put("T-0009", "DECLINED");
        expected.put("T-0010", "HELD_FOR_REVIEW");
        expected.put("T-0011", "SETTLED");
        for (var e : expected.entrySet()) { // order matters: T-0006..T-0008 build the structuring pattern
            Map<String, Object> r = submit(e.getKey());
            assertThat(r.get("outcome")).as(e.getKey()).isEqualTo(e.getValue());
            if (e.getKey().equals("T-0008")) {
                assertThat(((Map<String, Object>) r.get("verification")).get("decision")).isEqualTo("APPROVE");
                assertThat(((Map<String, Object>) r.get("clearance")).get("rejection_code")).isEqualTo("NO_STRUCTURING");
            }
        }
    }

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void resubmittingTheSameTransactionIsIdempotent() throws Exception {
        Map<String, Object> again = submit("T-0001");
        Map<String, Object> c = (Map<String, Object>) again.get("clearance");
        assertThat(c.get("idempotent_replay")).isEqualTo(true);
        assertThat((String) c.get("settlement_id")).startsWith("STL-");
    }

    @Test
    @Order(3)
    @SuppressWarnings("unchecked")
    void ledgerProxyAndConsoleEndpoints() throws Exception {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) call("GET", "/api/v1/ledger?limit=50", null).get("_items");
        assertThat(rows).extracting(m -> m.get("transaction_id")).contains("T-0001", "T-0008");
        List<Map<String, Object>> customers = (List<Map<String, Object>>) call("GET", "/api/v1/customers", null).get("_items");
        assertThat(customers).hasSize(8).allSatisfy(c -> {
            assertThat(c).doesNotContainKey("sin");
            assertThat((String) c.get("sin_masked")).startsWith("***-***-");
        });
    }

    @Test
    @Order(4)
    void internalEndpointRequiresSignatureAndBadInputIs400() throws Exception {
        assertThat(call("POST", "/internal/v1/transactions", Map.of("customer_id", "C1001")).get("_status")).isEqualTo(401);
        Map<String, Object> bad = call("POST", "/api/v1/verify", Map.of("customer_id", "C1001"));
        assertThat(bad.get("_status")).isEqualTo(400);
        assertThat(bad.get("error")).isEqualTo("validation_error");
    }
}
