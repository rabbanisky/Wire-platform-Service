package com.wireplatform.uwt;

import com.mongodb.MongoException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import com.wireplatform.common.web.Correlation;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Redelivers wires that App 2 could not take (PENDING_RETRY) and wires left mid-flight by a dead pod. A Mongo
 * lock makes one pod across both regions do it at a time; each delivery reuses the wire's transaction id, so
 * App 2's idempotency guarantees a wire never settles twice.
 */
@Component
class OutboxRetrier implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OutboxRetrier.class);

    private final WireStore store;
    private final WireService service;
    private final UwtProperties props;
    private final Clock clock;
    private final String owner;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();

    OutboxRetrier(WireStore store, WireService service, UwtProperties props, Clock clock, MeterRegistry registry) {
        this.store = store;
        this.service = service;
        this.props = props;
        this.clock = clock;
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "pod";
        }
        this.owner = host + "-" + UUID.randomUUID().toString().substring(0, 8);
        Gauge.builder("wire.outbox.pending", pending, AtomicLong::get)
                .description("Wires waiting for redelivery to App 2").register(registry);
        Gauge.builder("wire.outbox.oldest.age", oldestAgeSeconds, AtomicLong::get).baseUnit("seconds")
                .description("Age of the oldest accepted wire without a final status").register(registry);
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            store.createIndexes();
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error_category", "database").addKeyValue("error", e.toString())
                    .log("index_creation_deferred");
        }
    }

    /** A redelivery has no incoming request, so it gets its own ids to follow it across services. */
    private void redeliver(String id, Instant staleBefore) {
        String requestId = Correlation.newRequestId();
        MDC.put(Correlation.MDC_REQUEST_ID, requestId);
        MDC.put(Correlation.MDC_TRACE_ID, requestId);
        try {
            service.redeliver(id, staleBefore).ifPresent(w -> log.atInfo().addKeyValue("transaction_id", id)
                    .addKeyValue("status", w.status()).addKeyValue("attempts", w.attempts()).log("outbox_redelivery"));
        } finally {
            MDC.remove(Correlation.MDC_REQUEST_ID);
            MDC.remove(Correlation.MDC_TRACE_ID);
        }
    }

    /** Its own error handling: a failed measurement must never stop redelivery. */
    private void measureOldest(Instant now) {
        try {
            oldestAgeSeconds.set(store.oldestUnfinished()
                    .map(created -> Math.max(0, Duration.between(created, now).toSeconds())).orElse(0L));
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error_category", e instanceof MongoException ? "database" : "unexpected")
                    .addKeyValue("error", e.toString()).log("outbox_age_failed");
        }
    }

    @Scheduled(fixedDelayString = "${wire.uwt.outbox.poll-interval:10s}", initialDelayString = "5s")
    void poll() {
        try {
            Instant now = clock.instant();
            pending.set(store.countByStatus(WireModels.PENDING_RETRY));
            measureOldest(now);
            if (!store.tryLock("outbox", owner, now, now.plus(props.outbox().lockTtl()))) {
                return;
            }
            var due = store.due(now, now.minus(props.outbox().staleAfter()), props.outbox().batchSize());
            Instant staleBefore = now.minus(props.outbox().staleAfter());
            for (String id : due) {
                Instant renewed = clock.instant();
                // renewed before each wire: the batch can run far longer than the lock time
                if (!store.tryLock("outbox", owner, renewed, renewed.plus(props.outbox().lockTtl()))) {
                    log.atWarn().addKeyValue("error_category", "leadership").log("outbox_lock_lost");
                    break;
                }
                redeliver(id, staleBefore);
            }
            if (!due.isEmpty()) {
                pending.set(store.countByStatus(WireModels.PENDING_RETRY));
            }
        } catch (RuntimeException e) {
            boolean database = e instanceof MongoException;
            var event = log.atWarn().addKeyValue("error_category", database ? "database" : "unexpected")
                    .addKeyValue("error_type", e.getClass().getName()).addKeyValue("error", e.toString());
            if (!database) {
                event = event.setCause(e);
            }
            event.log("outbox_poll_failed");
        }
    }
}
