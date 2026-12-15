package com.wireplatform.publisher;

import static com.mongodb.client.model.Filters.eq;

import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.client.MongoChangeStreamCursor;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Leader-only loop: open a change stream on wire-clearance.ledger (inserts), publish each entry, then save the
 * resume token in analytics_checkpoint. The token is saved only AFTER the sink acknowledged, so a crash or a
 * Pub/Sub outage re-sends from the last acknowledged entry (at-least-once; BigQuery dedups by transaction_id).
 * When there is no usable token (first start, or the oplog no longer holds it) the leader first replays the ledger
 * itself from the last published entry, so nothing is skipped.
 */
@Component
public class LedgerStreamer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LedgerStreamer.class);
    static final String CHECKPOINT_ID = "ledger-to-pubsub";
    private static final int CHANGE_STREAM_HISTORY_LOST = 286;
    /** Replay starts this far before the last published entry: transactions can commit out of order. */
    private static final Duration REPLAY_OVERLAP = Duration.ofMinutes(5);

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
    /** When the oldest entry still waiting to be published was written; null when none is waiting. */
    private final AtomicReference<Instant> waitingSince = new AtomicReference<>();
    private final AtomicLong lastProgress = new AtomicLong(System.currentTimeMillis());
    private final Counter published;
    private final Counter failures;
    private final Timer publishOk;
    private final Timer publishError;
    private final AtomicBoolean lastPublishFailed = new AtomicBoolean();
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
        this.publishOk = publishTimer(registry, "success");
        this.publishError = publishTimer(registry, "error");
        Gauge.builder("wire.ledger.stream.lag.seconds", this, s -> s.lag().toMillis() / 1000.0)
                .description("Seconds between a ledger entry being written and being published").register(registry);
        Gauge.builder("wire.publisher.is.leader", leader, v -> v.get() ? 1 : 0)
                .description("1 on the pod that holds the publishing lease").register(registry);
    }

    private static Timer publishTimer(MeterRegistry registry, String outcome) {
        return Timer.builder("wire.ledger.publish").description("Time to have one event accepted by the sink")
                .serviceLevelObjectives(Duration.ofMillis(100), Duration.ofMillis(500), Duration.ofSeconds(1),
                        Duration.ofSeconds(5), Duration.ofSeconds(30))
                .tag("outcome", outcome).register(registry);
    }

    /** True on the leader while its latest attempt to publish has failed. */
    public boolean lastPublishFailed() {
        return leader.get() && lastPublishFailed.get();
    }

    public boolean isLeader() {
        return leader.get();
    }

    public boolean isStreaming() {
        return streaming.get();
    }

    /** Keeps growing while an entry cannot be published. */
    public Duration lag() {
        Instant since = waitingSince.get();
        return Duration.ofMillis(since == null ? lagMillis.get()
                : Math.max(0, clock.instant().toEpochMilli() - since.toEpochMilli()));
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
                log.atWarn().addKeyValue("error_category", "database").addKeyValue("error", e.toString())
                        .log("lease_release_failed");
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
                    onHistoryLost();
                } else {
                    streamError(e);
                }
                failures.increment();
                sleep(Duration.ofSeconds(2));
            } catch (Exception e) {
                if (!running.get()) {
                    break;
                }
                failures.increment();
                streamError(e);
                sleep(Duration.ofSeconds(2));
            } finally {
                streaming.set(false);
            }
        }
    }

    /** Database and publish failures are expected during an outage: one line each. Anything else keeps its stack. */
    private static void streamError(Exception e) {
        boolean database = e instanceof MongoException;
        boolean publish = e instanceof ExecutionException || e instanceof TimeoutException;
        var event = log.atWarn()
                .addKeyValue("error_category", database ? "database" : publish ? "publish" : "unexpected")
                .addKeyValue("error_type", e.getClass().getName())
                .addKeyValue("error", e.toString());
        if (!database && !publish) {
            event = event.setCause(e);
        }
        event.log("ledger_stream_error");
    }

    private boolean renewLease() {
        Instant now = clock.instant();
        boolean ok = lease.acquireOrRenew(now, now.plus(props.leaseTtl()));
        if (!ok) {
            waitingSince.set(null); // the other pod reports the lag now
            lastPublishFailed.set(false);
            lagMillis.set(0);
        }
        if (ok != leader.getAndSet(ok)) {
            log.atInfo().addKeyValue("holder", lease.holder()).log(ok ? "lease_acquired" : "lease_lost");
        }
        return ok;
    }

    /** The oplog no longer holds the saved token: drop it and keep the last published time to replay from. */
    void onHistoryLost() {
        log.atError().addKeyValue("error_category", "database")
                .addKeyValue("action", "replaying the ledger from the last published entry")
                .log("change_stream_history_lost");
        checkpoints.updateOne(eq("_id", CHECKPOINT_ID), Updates.unset("resume_token"));
    }

    private void stream() throws Exception {
        Document cp = checkpoints.find(eq("_id", CHECKPOINT_ID)).first();
        var watch = ledger.watch(List.of(Aggregates.match(Filters.in("operationType", List.of("insert")))))
                .maxAwaitTime(1, TimeUnit.SECONDS);
        boolean resume = cp != null && cp.get("resume_token") instanceof Document;
        if (resume) {
            watch = watch.resumeAfter(BsonDocument.parse(((Document) cp.get("resume_token")).toJson()));
        }
        // the stream is opened before any replay, so entries written during the replay are not missed
        try (MongoChangeStreamCursor<ChangeStreamDocument<Document>> cursor = watch.cursor()) {
            streaming.set(true);
            log.atInfo().addKeyValue("resumed", resume).log("ledger_stream_opened");
            Instant nextRenew = clock.instant().plus(props.leaseRenew());
            if (!resume) {
                if (!replay(cp)) {
                    return;
                }
                saveToken(cursor.getResumeToken());
            }
            while (running.get()) {
                ChangeStreamDocument<Document> ev = cursor.tryNext();
                if (ev != null && ev.getFullDocument() != null) {
                    publish(ev.getFullDocument(), ev.getResumeToken());
                } else if (ev == null && waitingSince.get() == null) {
                    lagMillis.set(0); // caught up
                    lastProgress.set(System.currentTimeMillis());
                }
                if (clock.instant().isAfter(nextRenew)) {
                    if (!renewLease()) {
                        log.atWarn().addKeyValue("error_category", "leadership").log("lease_lost_while_streaming");
                        return;
                    }
                    nextRenew = clock.instant().plus(props.leaseRenew());
                }
            }
        }
    }

    /**
     * Publishes ledger entries directly, oldest first: all of them when nothing was ever published, otherwise those
     * from just before the last published one. Returns false if stopped or no longer leader.
     */
    private boolean replay(Document cp) throws Exception {
        Date last = cp == null ? null : cp.getDate("last_processed_at") != null
                ? cp.getDate("last_processed_at") : cp.getDate("updated_at");
        Bson filter = last == null ? new Document()
                : Filters.gte("processed_at", Date.from(last.toInstant().minus(REPLAY_OVERLAP)));
        Instant nextRenew = clock.instant().plus(props.leaseRenew());
        long count = 0;
        for (Document doc : ledger.find(filter).sort(Sorts.ascending("processed_at"))) {
            if (!running.get()) {
                return false;
            }
            publish(doc, null);
            count++;
            if (clock.instant().isAfter(nextRenew)) {
                if (!renewLease()) {
                    return false;
                }
                nextRenew = clock.instant().plus(props.leaseRenew());
            }
        }
        waitingSince.set(null);
        if (count > 0) {
            log.atInfo().addKeyValue("entries", count).log("ledger_replayed");
        }
        return true;
    }

    /** Publishes one entry and records progress; the token is null during a replay. */
    private void publish(Document doc, BsonDocument token) throws Exception {
        Date processed = doc.getDate("processed_at");
        Instant now = clock.instant();
        waitingSince.compareAndSet(null, processed == null ? now : processed.toInstant());
        send(LedgerEvents.toMessage(doc, now), doc.getString("customer_id"));
        List<Bson> sets = new ArrayList<>(List.of(Updates.set("last_transaction_id", doc.getString("transaction_id")),
                Updates.set("updated_at", Date.from(now))));
        if (processed != null) {
            sets.add(Updates.max("last_processed_at", processed));
        }
        if (token != null) {
            sets.add(Updates.set("resume_token", Document.parse(token.toJson())));
        }
        save(Updates.combine(sets));
        published.increment();
        lagMillis.set(processed == null ? 0 : Math.max(0, clock.instant().toEpochMilli() - processed.getTime()));
        waitingSince.set(null);
        lastProgress.set(System.currentTimeMillis());
    }

    private void send(String message, String orderingKey) throws Exception {
        long start = System.nanoTime();
        boolean accepted = false;
        try {
            sink.publish(message, orderingKey);
            accepted = true;
        } finally {
            (accepted ? publishOk : publishError).record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            lastPublishFailed.set(!accepted);
        }
    }

    private void saveToken(BsonDocument token) {
        if (token != null && checkpoints.countDocuments(eq("_id", CHECKPOINT_ID)) > 0) {
            save(Updates.set("resume_token", Document.parse(token.toJson())));
        }
    }

    private void save(Bson change) {
        checkpoints.updateOne(eq("_id", CHECKPOINT_ID), change, new UpdateOptions().upsert(true));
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
