package com.wireplatform.publisher;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Needs MONGO_TEST_URI pointing at a replica set (change streams). Uses the log sink. */
class PublisherIT {

    private static final String DB = "wire-clearance-publisher-it";
    private static MongoClient client;
    private static MongoDatabase db;
    private static ConfigurableApplicationContext app;

    @BeforeAll
    static void start() {
        String uri = System.getenv("MONGO_TEST_URI");
        assumeTrue(uri != null && !uri.isBlank(), "MONGO_TEST_URI not set");
        client = MongoClients.create(uri);
        db = client.getDatabase(DB);
        db.drop();
        app = new SpringApplicationBuilder(PublisherApplication.class).run(
                "--server.port=0", "--management.server.port=0", "--wire.mongo.uri=" + uri, "--wire.mongo.database=" + DB,
                "--wire.publisher.sink=log", "--wire.publisher.lease-renew=1s", "--wire.publisher.lease-ttl=5s");
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            SpringApplication.exit(app);
        }
        if (client != null) {
            client.close();
        }
    }

    @Test
    void publishesNewLedgerEntriesAndCheckpoints() throws Exception {
        LedgerStreamer streamer = app.getBean(LedgerStreamer.class);
        waitFor(streamer::isStreaming, 20_000);
        assertThat(streamer.isLeader()).isTrue();

        for (int i = 1; i <= 3; i++) {
            db.getCollection("ledger").insertOne(new Document("_id", "IT-" + i).append("transaction_id", "IT-" + i)
                    .append("customer_id", "C-100").append("amount", new Decimal128(new BigDecimal("10.00")))
                    .append("currency", "CAD").append("status", "SETTLED").append("checks", List.of())
                    .append("processed_at", Date.from(Instant.now())).append("region", "local"));
        }
        waitFor(() -> {
            Document cp = db.getCollection("analytics_checkpoint").find(eq("_id", LedgerStreamer.CHECKPOINT_ID)).first();
            return cp != null && "IT-3".equals(cp.getString("last_transaction_id"));
        }, 20_000);

        Document lease = db.getCollection("leader_lease").find(eq("_id", "ledger-publisher")).first();
        assertThat(lease).isNotNull();
        assertThat(lease.getDate("expires_at")).isAfter(new Date());
    }

    private static void waitFor(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                throw new AssertionError("condition not met within " + timeoutMs + " ms");
            }
            Thread.sleep(200);
        }
    }
}
