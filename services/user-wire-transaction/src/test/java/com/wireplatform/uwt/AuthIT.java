package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Sign-in rules against the running service, with tokens signed by a key made for the test. The production decoder
 * differs only in where it gets the key (Google's published keys), and the production validator is used here.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "wire.auth.enabled=true", "wire.auth.google-client-id=test-client",
        "wire.auth.users=alice@example.com,bob@example.com", "wire.auth.analysts=ann@example.com",
        "wire.auth.admins=root@example.com"})
class AuthIT {

    static final RSAKey KEY = key("test-key");
    static final RSAKey OTHER_KEY = key("other-key");
    static final AppTwoStub APP_TWO = new AppTwoStub();

    static RSAKey key(String id) {
        try {
            return new RSAKeyGenerator(2048).keyID(id).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class TestKeys {
        @Bean
        @Primary
        JwtDecoder testDecoder(AuthProperties props) throws Exception {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
            decoder.setJwtValidator(AuthConfig.validator(props));
            return decoder;
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "uwt-auth-" + UUID.randomUUID().toString().substring(0, 8));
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

    // ---------------------------------------------------------------- tokens and calls

    static String token(String email, String audience, String issuer, boolean verified, Instant expires, RSAKey signer) {
        try {
            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject("sub-" + email)
                    .issueTime(Date.from(Instant.now().minusSeconds(60))).expirationTime(Date.from(expires))
                    .claim("email_verified", verified);
            if (email != null) {
                claims.claim("email", email);
            }
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signer.getKeyID()).build(), claims.build());
            jwt.sign(new RSASSASigner(signer));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String tokenFor(String email) {
        return token(email, "test-client", "https://accounts.google.com", true, Instant.now().plusSeconds(600), KEY);
    }

    HttpResponse<String> call(String method, String path, String bearer, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String wire(String id) {
        return """
                {"transaction_id":"%s","customer_id":"C1001","trans_amount":100,"currency":"CAD",
                 "location":{"city":"Calgary","country":"CA"},"timestamp":"2026-12-08T10:15:00-07:00"}""".formatted(id);
    }

    // ---------------------------------------------------------------- anonymous and unknown callers

    @Test
    void anonymousCallersAreRefusedEverywhereInTheApi() throws Exception {
        for (String path : new String[] {"/api/v1/wires", "/api/v1/wires/X", "/api/v1/customers", "/api/v1/scenarios", "/api/v1/me"}) {
            HttpResponse<String> r = call("GET", path, null, null);
            assertThat(r.statusCode()).as(path).isEqualTo(401);
            assertThat(r.body()).contains("unauthorized");
        }
        assertThat(call("POST", "/api/v1/wires", null, wire("AUTH-ANON")).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/something-else", null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void thePageAndHealthStayPublic() throws Exception {
        assertThat(call("GET", "/", null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/app.js", null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/actuator/health/readiness", null, null).statusCode()).isEqualTo(200);
        HttpResponse<String> config = call("GET", "/api/v1/auth/config", null, null);
        assertThat(config.statusCode()).isEqualTo(200);
        assertThat(config.body()).contains("\"enabled\":true", "\"client_id\":\"test-client\"");
    }

    @Test
    void anAddressOnNoListIsForbidden() throws Exception {
        String stranger = tokenFor("stranger@example.com");
        assertThat(call("GET", "/api/v1/wires", stranger, null).statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/v1/wires", stranger, wire("AUTH-STRANGER")).statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/v1/wires/AUTH-STRANGER", stranger, null).statusCode()).isEqualTo(403);
    }

    @Test
    void tokensThatAreNotGoogleIdTokensForThisApplicationAreRefused() throws Exception {
        Instant later = Instant.now().plusSeconds(600);
        String[] bad = {
                "not-a-token",
                token("alice@example.com", "someone-elses-client", "https://accounts.google.com", true, later, KEY),
                token("alice@example.com", "test-client", "https://evil.example.com", true, later, KEY),
                token("alice@example.com", "test-client", "https://accounts.google.com", true, Instant.now().minusSeconds(3600), KEY),
                token("alice@example.com", "test-client", "https://accounts.google.com", false, later, KEY),
                token(null, "test-client", "https://accounts.google.com", true, later, KEY),
                token("alice@example.com", "test-client", "https://accounts.google.com", true, later, OTHER_KEY),
        };
        for (String t : bad) {
            assertThat(call("GET", "/api/v1/wires", t, null).statusCode()).as(t.substring(0, Math.min(20, t.length()))).isEqualTo(401);
        }
        // the same token, made right, is accepted
        assertThat(call("GET", "/api/v1/wires", tokenFor("alice@example.com"), null).statusCode()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- ownership

    @Test
    void aUserSeesAndOpensOnlyTheirOwnWires() throws Exception {
        String alice = tokenFor("alice@example.com");
        String bob = tokenFor("bob@example.com");
        assertThat(call("POST", "/api/v1/wires", alice, wire("AUTH-A1")).statusCode()).isEqualTo(201);
        assertThat(call("POST", "/api/v1/wires", bob, wire("AUTH-B1")).statusCode()).isEqualTo(201);

        HttpResponse<String> aliceList = call("GET", "/api/v1/wires?limit=200", alice, null);
        assertThat(aliceList.body()).contains("AUTH-A1").doesNotContain("AUTH-B1");
        assertThat(call("GET", "/api/v1/wires/AUTH-A1", alice, null).statusCode()).isEqualTo(200);
        HttpResponse<String> bobOpensAlices = call("GET", "/api/v1/wires/AUTH-A1", bob, null);
        assertThat(bobOpensAlices.statusCode()).isEqualTo(404);
        assertThat(bobOpensAlices.body()).doesNotContain("alice");
        assertThat(call("GET", "/api/v1/wires/AUTH-NEVER-SENT", bob, null).body()).isEqualTo(bobOpensAlices.body());
    }

    @Test
    void sendingAnotherUsersTransactionIdNeverReturnsTheirWire() throws Exception {
        assertThat(call("POST", "/api/v1/wires", tokenFor("alice@example.com"), wire("AUTH-A2")).statusCode()).isEqualTo(201);

        HttpResponse<String> bob = call("POST", "/api/v1/wires", tokenFor("bob@example.com"), wire("AUTH-A2"));

        assertThat(bob.statusCode()).isEqualTo(409);
        assertThat(bob.body()).doesNotContain("alice").doesNotContain("settlement");
        // the owner can still resend: same ID and content is answered from storage
        assertThat(call("POST", "/api/v1/wires", tokenFor("alice@example.com"), wire("AUTH-A2")).statusCode()).isEqualTo(200);
    }

    @Test
    void analystsAndAdministratorsSeeEveryonesWires() throws Exception {
        assertThat(call("POST", "/api/v1/wires", tokenFor("alice@example.com"), wire("AUTH-A3")).statusCode()).isEqualTo(201);
        for (String who : new String[] {"ann@example.com", "root@example.com"}) {
            String t = tokenFor(who);
            assertThat(call("GET", "/api/v1/wires?limit=200", t, null).body()).as(who).contains("AUTH-A3");
            assertThat(call("GET", "/api/v1/wires/AUTH-A3", t, null).statusCode()).as(who).isEqualTo(200);
        }
    }

    @Test
    void theSubmitterIsTheVerifiedAddressNotAHeaderTheClientSets() throws Exception {
        HttpResponse<String> r = call("POST", "/api/v1/wires", tokenFor("alice@example.com"), wire("AUTH-A4"),
                "X-Goog-Authenticated-User-Email", "accounts.google.com:root@example.com");

        assertThat(r.statusCode()).isEqualTo(201);
        assertThat(r.body()).contains("\"submitted_by\":\"alice@example.com\"").doesNotContain("root@example.com");
    }

    // ---------------------------------------------------------------- what each role may read

    @Test
    void usersGetOnlyNamesInTheCustomerListAndAnalystsGetTheRest() throws Exception {
        HttpResponse<String> user = call("GET", "/api/v1/customers", tokenFor("alice@example.com"), null);
        assertThat(user.statusCode()).isEqualTo(200);
        assertThat(user.body()).contains("Aisha Rahman").doesNotContain("412 17 Ave").doesNotContain("wire_limit").doesNotContain("sin_masked");

        HttpResponse<String> analyst = call("GET", "/api/v1/customers", tokenFor("ann@example.com"), null);
        assertThat(analyst.body()).contains("412 17 Ave", "wire_limit");
    }

    @Test
    void meReportsTheAddressAndRoles() throws Exception {
        assertThat(call("GET", "/api/v1/me", tokenFor("alice@example.com"), null).body())
                .contains("\"email\":\"alice@example.com\"", "\"analyst\":false", "\"user\"").doesNotContain("admin");
        assertThat(call("GET", "/api/v1/me", tokenFor("root@example.com"), null).body())
                .contains("\"admin\"", "\"analyst\"", "\"user\"", "\"analyst\":true");
    }
}
