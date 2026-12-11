package com.wireplatform.publisher;

import static com.mongodb.client.model.Filters.eq;

import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.client.MongoChangeStreamCursor;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.bson.BsonDocument;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Leader-only loop: open a change stream on wire-clearance.ledger (inserts), publish each entry, then save the
 * resume token in analytics_checkpoint. The token is saved only AFTER the sink acknowledged, so a crash or a
 * Pub/Sub outage re-sends from the last acknowledged entry (at-least-once; BigQuery dedups by transaction_id).
 */
@Component
public class LedgerStreamer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LedgerStreamer.class);
    static final String CHECKPOINT_ID = "ledger-to-pubsub";
    private static final int CHANGE_STREAM_HISTORY_LOST = 286;

    private final MongoCollection<Document> ledger;
    private final MongoCollection<Document> checkpoints;
    private final LedgerSink sink;
    private final LeaderLease lease;
    private final PublisherProperties props;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean leader = new AtomicBoolean();
    private final AtomicBoolean streaming = new AtomicBoolean();
    private final AtomicLong lagMillis = new AtomicLong();
    private final AtomicLong lastProgress = new AtomicLong(System.currentTimeMillis());
    private final Counter published;
    private final Counter failures;
    private Thread worker;

    public LedgerStreamer(MongoDatabase db, LedgerSink sink, PublisherProperties props, Clock clock,
                          MeterRegistry registry, @Value("${wire.region:local}") String region) {
        this.ledger = db.getCollection("ledger");
        this.checkpoints = db.getCollection("analytics_checkpoint");
        this.sink = sink;
        this.props = props;
        this.clock = clock;
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "pod";
        }
        this.lease = new LeaderLease(db, props.leaseName(), region + "/" + host + "-" + UUID.randomUUID().toString().substring(0, 6), region);
        this.published = Counter.builder("wire.ledger.published").description("Ledger events published").register(registry);
        this.failures = Counter.builder("wire.ledger.publish.errors").description("Publish or stream failures").register(registry);
        Gauge.builder("wire.ledger.stream.lag.seconds", lagMillis, v -> v.get() / 1000.0)
                .description("Seconds between a ledger entry being written and being published").register(registry);
        Gauge.builder("wire.publisher.is.leader", leader, v -> v.get() ? 1 : 0)
                .description("1 on the pod that holds the publishing lease").register(registry);
    }

    public boolean isLeader() {
        return leader.get();
    }

    public boolean isStreaming() {
        return streaming.get();
    }

    public Duration lag() {
        return Duration.ofMillis(lagMillis.get());
    }

    // ---------------------------------------------------------------- lifecycle
    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            worker = Thread.ofPlatform().name("ledger-streamer").daemon(true).start(this::loop);
        }
    }

    @Override
    public void stop() {
        running.set(false);
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (leader.get()) {
            try {
                lease.release(); // let the standby take over at once
            } catch (MongoException e) {
                log.warn("lease_release_failed error={}", e.toString());
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    // ---------------------------------------------------------------- loop
    private void loop() {
        while (running.get()) {
            try {
                if (!renewLease()) {
                    sleep(props.leaseRenew());
                    continue;
                }
                stream();
            } catch (MongoCommandException e) {
                if (e.getErrorCode() == CHANGE_STREAM_HISTORY_LOST) {
                    // oplog no longer holds the saved position: restart from now; the nightly reconcile reports the gap
                    log.error("change_stream_history_lost: restarting from now; run the reconcile job for the gap");
                    checkpoints.deleteOne(eq("_id", CHECKPOINT_ID));
                } else {
                    log.warn("ledger_stream_error error={}", e.toString());
                }
                failures.increment();
                sleep(Duration.ofSeconds(2));
            } catch (Exception e) {
                if (!running.get()) {
                    break;
                }
                failures.increment();
                log.warn("ledger_stream_error error={}", e.toString());
                sleep(Duration.ofSeconds(2));
            } finally {
                streaming.set(false);
            }
        }
    }

    private boolean renewLease() {
        Instant now = clock.instant();
        boolean ok = lease.acquireOrRenew(now, now.plus(props.leaseTtl()));
        if (ok != leader.getAndSet(ok)) {
            log.info(ok ? "lease_acquired holder={}" : "lease_lost holder={}", lease.holder());
        }
        return ok;
    }

    private void stream() throws Exception {
        Document cp = checkpoints.find(eq("_id", CHECKPOINT_ID)).first();
        var watch = ledger.watch(List.of(Aggregates.match(Filters.in("operationType", List.of("insert")))))
                .maxAwaitTime(1, TimeUnit.SECONDS);
        if (cp != null && cp.get("resume_token") instanceof Document token) {
            watch = watch.resumeAfter(BsonDocument.parse(token.toJson()));
        }
        Instant nextRenew = clock.instant().plus(props.leaseRenew());
        try (MongoChangeStreamCursor<ChangeStreamDocument<Document>> cursor = watch.cursor()) {
            streaming.set(true);
            log.info("ledger_stream_opened resumed={}", cp != null);
            while (running.get()) {
                ChangeStreamDocument<Document> ev = cursor.tryNext();
                if (ev != null && ev.getFullDocument() != null) {
                    Document doc = ev.getFullDocument();
                    Instant now = clock.instant();
                    sink.publish(LedgerEvents.toMessage(doc, now), doc.getString("customer_id"));
                    checkpoints.replaceOne(eq("_id", CHECKPOINT_ID), new Document("_id", CHECKPOINT_ID)
                                    .append("resume_token", Document.parse(ev.getResumeToken().toJson()))
                                    .append("last_transaction_id", doc.getString("transaction_id"))
                                    .append("updated_at", Date.from(now)),
                            new ReplaceOptions().upsert(true));
                    published.increment();
                    Date processed = doc.getDate("processed_at");
                    lagMillis.set(processed == null ? 0 : Math.max(0, now.toEpochMilli() - processed.getTime()));
                    lastProgress.set(System.currentTimeMillis());
                } else if (ev == null) {
                    lagMillis.set(0); // caught up
                    lastProgress.set(System.currentTimeMillis());
                }
                if (clock.instant().isAfter(nextRenew)) {
                    if (!renewLease()) {
                        log.warn("lease_lost_while_streaming: stopping stream");
                        return;
                    }
                    nextRenew = clock.instant().plus(props.leaseRenew());
                }
            }
        }
    }

    /** Milliseconds since the loop last made progress (caught up or published). */
    long millisSinceProgress() {
        return System.currentTimeMillis() - lastProgress.get();
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
