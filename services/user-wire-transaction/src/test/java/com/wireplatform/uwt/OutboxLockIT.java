package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A batch that runs longer than the lock time must not let a second retrier start on the same wires. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OutboxLockIT {

    static final AppTwoStub APP_TWO = new AppTwoStub();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("wire.mongo.uri", () -> System.getenv("MONGO_TEST_URI"));
        r.add("wire.mongo.database", () -> "uwt-lock-" + UUID.randomUUID().toString().substring(0, 8));
        r.add("wire.uwt.verification.url", APP_TWO::url);
        r.add("wire.uwt.verification.timeout", () -> "2s");
        r.add("wire.uwt.outbox.lock-ttl", () -> "1500ms");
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
    void lockIsHeldForTheWholeBatch() throws Exception {
        APP_TWO.script = n -> AppTwoStub.Reply.settled(700);
        Instant anHourAgo = Instant.now().minus(Duration.ofHours(1));
        for (int i = 1; i <= 6; i++) {
            store.insertReceived(Wires.stored("LOCK-" + i, anHourAgo));
        }

        waitFor(() -> APP_TWO.calls.get() >= 4);   // over 2 s into the batch, past the 1.5 s lock time
        Instant now = Instant.now();
        assertThat(store.tryLock("outbox", "another-pod", now, now.plusSeconds(1))).isFalse();

        waitFor(() -> store.countByStatus("SETTLED") == 6);
        assertThat(APP_TWO.calls.get()).isEqualTo(6);
        db.drop();
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).isBefore(deadline);
            Thread.sleep(50);
        }
    }
}
