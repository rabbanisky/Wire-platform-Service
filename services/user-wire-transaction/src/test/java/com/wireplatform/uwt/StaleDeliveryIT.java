package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A slow first attempt that fails late must not undo the result a later attempt already recorded. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StaleDeliveryIT {

    static final AppTwoStub APP_TWO = new AppTwoStub();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "uwt-stale-" + UUID.randomUUID().toString().substring(0, 8));
        r.add("wire.uwt.verification.url", APP_TWO::url);
        r.add("wire.uwt.verification.timeout", () -> "3s");
        r.add("wire.uwt.outbox.stale-after", () -> "500ms");
        r.add("wire.uwt.outbox.poll-interval", () -> "200ms");
    }

    @AfterAll
    static void stop() {
        APP_TWO.close();
    }

    @Autowired
    WireService service;
    @Autowired
    WireStore store;
    @Autowired
    MongoDatabase db;

    @Test
    void lateFailureDoesNotOverwriteASettledWire() {
        // call 1 hangs past the retrier's first run, then fails; the retrier's call 2 settles meanwhile
        APP_TWO.script = n -> n == 1 ? AppTwoStub.Reply.unavailable(8000) : AppTwoStub.Reply.settled(0);

        var created = service.create(Wires.request("STALE-1", "2500"), "tester");

        assertThat(APP_TWO.calls.get()).isGreaterThanOrEqualTo(2);
        assertThat(store.get("STALE-1").orElseThrow().status()).isEqualTo("SETTLED");
        assertThat(created.wire().status()).isEqualTo("SETTLED");
        db.drop();
    }
}
