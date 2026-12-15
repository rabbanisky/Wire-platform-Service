package com.wireplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole journey through the public entry point only: UI API of User-wire-transaction (App 1) ->
 * customer-verification (App 2) -> transaction-clearance -> MongoDB. Runs against e2e.baseUrl (local run or
 * the staging Gateway in the release pipeline) and is skipped when no URL is given.
 *
 * Scenario ids are fixed (T-0001..T-0011), so a re-run against the same database is answered idempotently
 * with the stored outcome and the expected results stay the same. Those replays never reach App 2, so one more
 * wire with a new SMOKE- id is submitted on every run to show that a wire still goes all the way through.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class WireJourneyE2EIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static String base;
    /** Pins every request to one colour through the Gateway (x-wire-track), used to smoke-test before cutover. */
    private static String track;
    /** Google ID token for the signed-in public API (release pipeline); null when the API is open (local runs). */
    private static String token;
    private static final String NEW_ID = "SMOKE-" + UUID.randomUUID();

    /** Expected final outcome per scenario, identical to the Python platform. Order matters for structuring. */
    private static final Map<String, String> EXPECTED = new LinkedHashMap<>();

    static {
        EXPECTED.put("T-0001", "SETTLED");
        EXPECTED.put("T-0002", "SETTLED");
        EXPECTED.put("T-0003", "HELD_FOR_REVIEW");
        EXPECTED.put("T-0004", "DECLINED");
        EXPECTED.put("T-0005", "DECLINED");
        EXPECTED.put("T-0006", "SETTLED");
        EXPECTED.put("T-0007", "SETTLED");
        EXPECTED.put("T-0008", "REJECTED");
        EXPECTED.put("T-0009", "DECLINED");
        EXPECTED.put("T-0010", "HELD_FOR_REVIEW");
        EXPECTED.put("T-0011", "SETTLED");
    }

    @BeforeAll
    static void target() {
        String url = System.getProperty("e2e.baseUrl", System.getenv("E2E_BASE_URL"));
        assumeTrue(url != null && !url.isBlank(), "e2e.baseUrl not set: skipping end-to-end tests");
        base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        String t = System.getProperty("e2e.track", System.getenv("E2E_TRACK"));
        track = t == null || t.isBlank() ? null : t;
        String id = System.getProperty("e2e.token", System.getenv("E2E_TOKEN"));
        token = id == null || id.isBlank() ? null : id;
    }

    @Test
    @Order(1)
    void appIsReadyAndServesTheUi() throws Exception {
        assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);
        HttpResponse<String> ui = get("/");
        assertThat(ui.statusCode()).isEqualTo(200);
        assertThat(ui.body()).contains("<form");
        assertThat(ui.headers().firstValue("Content-Security-Policy")).isPresent();
    }

    @Test
    @Order(2)
    void allElevenScenariosReachTheExpectedOutcome() throws Exception {
        JsonNode scenarios = JSON.readTree(get("/api/v1/scenarios").body());
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        for (JsonNode s : scenarios) {
            byId.put(s.get("transaction_id").asString(), s);
        }
        assertThat(byId.keySet()).containsAll(EXPECTED.keySet());

        Map<String, String> actual = new LinkedHashMap<>();
        for (String id : EXPECTED.keySet()) {
            JsonNode s = byId.get(id);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("transaction_id", id);
            body.put("customer_id", s.get("customer_id").asString());
            body.put("trans_amount", s.get("trans_amount").decimalValue());
            body.put("currency", s.path("currency").asString("CAD"));
            body.put("location", Map.of("city", s.get("location").get("city").asString(),
                    "country", s.get("location").get("country").asString()));
            body.put("timestamp", s.get("timestamp").asString());
            HttpResponse<String> r = post("/api/v1/wires", JSON.writeValueAsString(body));
            assertThat(r.statusCode()).as("%s -> %s", id, r.body()).isIn(200, 201);
            actual.put(id, JSON.readTree(r.body()).get("status").asString());
        }
        assertThat(actual).containsExactlyEntriesOf(EXPECTED);
    }

    @Test
    @Order(3)
    void resubmittingIsIdempotent() throws Exception {
        HttpResponse<String> before = get("/api/v1/wires/T-0001");
        assertThat(before.statusCode()).isEqualTo(200);
        JsonNode wire = JSON.readTree(before.body());
        Map<String, Object> body = Map.of("transaction_id", "T-0001", "customer_id", wire.get("customer_id").asString(),
                "trans_amount", wire.get("trans_amount").decimalValue(), "currency", wire.get("currency").asString(),
                "location", Map.of("city", wire.get("location").get("city").asString(),
                        "country", wire.get("location").get("country").asString()),
                "timestamp", wire.get("timestamp").asString());
        HttpResponse<String> again = post("/api/v1/wires", JSON.writeValueAsString(body));
        assertThat(again.statusCode()).isEqualTo(200);
        JsonNode replay = JSON.readTree(again.body());
        assertThat(replay.get("status").asString()).isEqualTo("SETTLED");
        assertThat(replay.get("clearance").get("settlement_id").asString())
                .isEqualTo(wire.get("clearance").get("settlement_id").asString());
    }

    @Test
    @Order(4)
    void invalidInputIsRejectedWithoutSaving() throws Exception {
        HttpResponse<String> r = post("/api/v1/wires",
                "{\"transaction_id\":\"E2E-BAD-1\",\"customer_id\":\"C1001\",\"trans_amount\":-5,\"currency\":\"CAD\"}");
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(get("/api/v1/wires/E2E-BAD-1").statusCode()).isEqualTo(404);
    }

    @Test
    @Order(5)
    void aNewWireIsVerifiedAndSettled() throws Exception {
        // small amount, home country, yesterday at noon: always approved and far below the daily cap
        String noonYesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1) + "T12:00:00-07:00";
        Map<String, Object> body = Map.of("transaction_id", NEW_ID, "customer_id", "C1001", "trans_amount", 1,
                "currency", "CAD", "location", Map.of("city", "Calgary", "country", "CA"), "timestamp", noonYesterday);
        HttpResponse<String> r = post("/api/v1/wires", JSON.writeValueAsString(body));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        JsonNode wire = JSON.readTree(r.body());
        assertThat(wire.get("status").asString()).as(r.body()).isEqualTo("SETTLED");
        assertThat(wire.get("clearance").get("settlement_id").asString()).startsWith("STL-");
    }

    @Test
    @Order(6)
    void wiresAreListedForTheUser() throws Exception {
        JsonNode list = JSON.readTree(get("/api/v1/wires?limit=200").body());
        assertThat(list.isArray()).isTrue();
        assertThat(list.findValuesAsString("transaction_id")).contains(NEW_ID);
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(pin(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, String json) throws Exception {
        return HTTP.send(pin(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30)))
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder pin(HttpRequest.Builder b) {
        HttpRequest.Builder pinned = track == null ? b : b.header("x-wire-track", track);
        return token == null ? pinned : pinned.header("Authorization", "Bearer " + token);
    }
}
