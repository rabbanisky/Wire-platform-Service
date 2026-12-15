package com.wireplatform.publisher;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/** Outages and lost positions must delay ledger events, never drop them, and the lag must show it. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
class LedgerStreamerIT {

    /** Records what was published; fails while {@code down}. */
    private static final class Sink implements LedgerSink {
        final List<String> ids = new CopyOnWriteArrayList<>();
        volatile boolean down;

        @Override
        public void publish(String json, String orderingKey) {
            if (down) {
                throw new IllegalStateException("sink down");
            }
            ids.add(JsonMapper.builder().build().readTree(json).get("transaction_id").asString());
        }
    }

    private final Sink sink = new Sink();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private MongoClient client;
    private MongoDatabase db;
    private LedgerStreamer streamer;

    @BeforeEach
    void connect() {
        client = MongoClients.create(System.getenv("MONGO_TEST_URI"));
        db = client.getDatabase("streamer-it");
        db.drop();
        db.createCollection("ledger");
        streamer = new LedgerStreamer(db, sink, new PublisherProperties("log", null, "l", Duration.ofSeconds(5),
                Duration.ofSeconds(1), Duration.ofSeconds(60)), Clock.systemUTC(), registry, "test");
    }

    @AfterEach
    void stop() {
        streamer.stop();
        db.drop();
        client.close();
    }

    private void insert(String id, Instant processedAt) {
        db.getCollection("ledger").insertOne(new Document("_id", id).append("transaction_id", id)
                .append("customer_id", "C-1").append("amount", new Decimal128(new BigDecimal("10.00")))
                .append("currency", "CAD").append("status", "SETTLED").append("checks", List.of())
                .append("processed_at", Date.from(processedAt)).append("region", "test"));
    }

    @Test
    void aFailedPublishIsReportedAndTimedUntilOneSucceeds() throws Exception {
        sink.down = true;
        streamer.start();
        waitFor(streamer::isStreaming);
        assertThat(streamer.lastPublishFailed()).isFalse();
        insert("HEALTH-1", Instant.now());
        waitFor(streamer::lastPublishFailed);
        assertThat(registry.get("wire.ledger.publish").tag("outcome", "error").timer().count()).isPositive();

        sink.down = false;

        waitFor(() -> sink.ids.contains("HEALTH-1"));
        waitFor(() -> !streamer.lastPublishFailed());
        assertThat(registry.get("wire.ledger.publish").tag("outcome", "success").timer().count()).isPositive();
    }

    @Test
    void lagGrowsWhileTheSinkIsDownAndClearsAfterwards() throws Exception {
        sink.down = true;
        streamer.start();
        waitFor(streamer::isStreaming);
        insert("LAG-1", Instant.now());

        Thread.sleep(4000);

        assertThat(streamer.lag()).isGreaterThan(Duration.ofSeconds(3));
        assertThat(registry.get("wire.ledger.stream.lag.seconds").gauge().value()).isGreaterThan(3.0);

        sink.down = false;
        waitFor(() -> sink.ids.contains("LAG-1"));
        waitFor(() -> streamer.lag().isZero());
    }

    @Test
    void entryThatFailedBeforeAnyPositionWasSavedIsStillPublished() throws Exception {
        sink.down = true;
        streamer.start();
        waitFor(streamer::isStreaming);
        insert("FIRST-1", Instant.now());
        Thread.sleep(1500);

        sink.down = false;

        waitFor(() -> sink.ids.contains("FIRST-1"));
    }

    @Test
    void entriesAreReplayedFromTheLastPublishedOneWhenThePositionIsGone() throws Exception {
        Instant lastPublished = Instant.now().minus(Duration.ofHours(1));
        insert("OLD", lastPublished.minus(Duration.ofHours(1)));
        insert("MISSED-1", lastPublished.plusSeconds(60));
        insert("MISSED-2", lastPublished.plusSeconds(120));
        db.getCollection("analytics_checkpoint").insertOne(new Document("_id", LedgerStreamer.CHECKPOINT_ID)
                .append("last_processed_at", Date.from(lastPublished)));

        streamer.start();
        waitFor(() -> sink.ids.size() >= 2);
        insert("NEW", Instant.now());
        waitFor(() -> sink.ids.contains("NEW"));

        assertThat(sink.ids).startsWith("MISSED-1", "MISSED-2").doesNotContain("OLD");
        Document cp = db.getCollection("analytics_checkpoint").find(eq("_id", LedgerStreamer.CHECKPOINT_ID)).first();
        assertThat(cp).containsKey("resume_token");
    }

    @Test
    void losingTheStreamHistoryKeepsTheLastPublishedTime() {
        Date last = new Date();
        db.getCollection("analytics_checkpoint").insertOne(new Document("_id", LedgerStreamer.CHECKPOINT_ID)
                .append("resume_token", new Document("_data", "gone")).append("last_processed_at", last));

        streamer.onHistoryLost();

        Document cp = db.getCollection("analytics_checkpoint").find(eq("_id", LedgerStreamer.CHECKPOINT_ID)).first();
        assertThat(cp).doesNotContainKey("resume_token").containsEntry("last_processed_at", last);
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            assertThat(System.currentTimeMillis()).as("timed out").isLessThan(end);
            Thread.sleep(100);
        }
    }
}
