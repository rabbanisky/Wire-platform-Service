package com.wireplatform.uwt;

import com.mongodb.MongoException;
import com.wireplatform.common.validation.InputLimits;
import com.wireplatform.uwt.WireModels.CreateWire;
import com.wireplatform.uwt.WireModels.InvalidWireException;
import com.wireplatform.uwt.WireModels.Location;
import com.wireplatform.uwt.WireModels.TransactionIdConflictException;
import com.wireplatform.uwt.WireModels.Wire;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Wire lifecycle in App 1: RECEIVED -> SUBMITTED -> SETTLED | REJECTED | HELD_FOR_REVIEW | DECLINED,
 * or SUBMITTED -> PENDING_RETRY -> (outbox) SUBMITTED ..., and FAILED after the last attempt.
 */
@Service
public class WireService {

    private static final Logger log = LoggerFactory.getLogger(WireService.class);
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern COUNTRY = Pattern.compile("^[A-Za-z]{2}$");
    private static final Set<String> OUTCOMES = Set.of(WireModels.SETTLED, WireModels.REJECTED,
            WireModels.HELD_FOR_REVIEW, WireModels.DECLINED);
    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final WireStore store;
    private final VerificationClient verification;
    private final UwtProperties props;
    private final MeterRegistry registry;
    private final Clock clock;
    private final String region;

    public WireService(WireStore store, VerificationClient verification, UwtProperties props, MeterRegistry registry,
                       Clock clock, @Value("${wire.region:local}") String region) {
        this.store = store;
        this.verification = verification;
        this.props = props;
        this.registry = registry;
        this.clock = clock;
        this.region = region;
        // Create every outcome counter at zero now: Managed Prometheus takes a new series' first value as its
        // baseline, so a counter created by the first FAILED wire would still read 0 and no alert would fire.
        for (String outcome : List.of(WireModels.SETTLED, WireModels.REJECTED, WireModels.HELD_FOR_REVIEW,
                WireModels.DECLINED, WireModels.PENDING_RETRY, WireModels.FAILED)) {
            registry.counter("wire.user.submissions", "outcome", outcome);
        }
        for (String outcome : List.of(WireModels.SETTLED, WireModels.REJECTED, WireModels.HELD_FOR_REVIEW,
                WireModels.DECLINED, WireModels.FAILED)) {
            completionTimer(outcome);
        }
    }

    /** Time from accepting a wire to its final status. */
    private Timer completionTimer(String outcome) {
        return Timer.builder("wire.completion").description("Time from accepting a wire to its final status")
                .serviceLevelObjectives(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(30),
                        Duration.ofSeconds(150), Duration.ofMinutes(5), Duration.ofMinutes(15))
                .tag("outcome", outcome).register(registry);
    }

    public record Created(Wire wire, boolean existing) {
    }

    /** Saves the wire first (so nothing is lost), then tries to deliver it once. */
    public Created create(CreateWire in, String submittedBy) {
        Wire w = validate(in, submittedBy);
        Optional<Wire> inserted = store.insertReceived(w);
        if (inserted.isEmpty()) {
            return replay(w);
        }
        log.atInfo().addKeyValue("transaction_id", w.transactionId()).addKeyValue("customer_id", w.customerId())
                .log("wire_received");
        try {
            return new Created(deliver(w.transactionId()), false);
        } catch (MongoException e) {
            // the wire is saved: say so, and leave it to the outbox, which picks up wires left mid-flight
            log.atError().addKeyValue("error_category", "database").addKeyValue("transaction_id", w.transactionId())
                    .addKeyValue("error", e.toString()).log("wire_delivery_deferred");
            return new Created(w, false);
        }
    }

    /** An id that already exists returns the stored wire, but only if the request describes the same wire. */
    private Created replay(Wire request) {
        Wire stored = store.get(request.transactionId()).orElseThrow();
        boolean same = stored.customerId().equals(request.customerId())
                && stored.transAmount().compareTo(request.transAmount()) == 0
                && stored.currency().equals(request.currency())
                && stored.location().equals(request.location())
                && sameTime(stored.timestamp(), request.timestamp());
        if (!same) {
            log.atWarn().addKeyValue("error_category", "conflict").addKeyValue("transaction_id", request.transactionId())
                    .addKeyValue("submitted_by", request.submittedBy()).log("wire_id_conflict");
            throw new TransactionIdConflictException("Transaction ID " + request.transactionId()
                    + " is already used by a different wire. Use a new ID to send this one.");
        }
        return new Created(stored, true);
    }

    /** Equal when written with the same local time and offset; "Z" and "+00:00" are the same. */
    private static boolean sameTime(String a, String b) {
        try {
            return OffsetDateTime.parse(a).equals(OffsetDateTime.parse(b));
        } catch (DateTimeParseException e) {
            return a.equals(b);
        }
    }

    /** First delivery of a just-saved wire. */
    public Wire deliver(String id) {
        return store.claimForSubmit(id, clock.instant()).map(this::attempt)
                .orElseGet(() -> store.get(id).orElseThrow()); // already taken by another attempt
    }

    /** Redelivery by the outbox. Empty if the wire is no longer due. */
    public Optional<Wire> redeliver(String id, Instant staleBefore) {
        return store.claimDue(id, clock.instant(), staleBefore).map(this::attempt);
    }

    private Wire attempt(Wire w) {
        String id = w.transactionId();
        VerificationClient.Response r;
        try {
            r = verification.submit(payload(w));
        } catch (VerificationClient.Unavailable e) {
            return retryOrFail(w, "verification unreachable: " + e.getMessage());
        }
        Map<String, Object> body = r.body();
        Object outcome = body.get("outcome");
        @SuppressWarnings("unchecked")
        Map<String, Object> ver = (Map<String, Object>) body.get("verification");
        @SuppressWarnings("unchecked")
        Map<String, Object> clr = (Map<String, Object>) body.get("clearance");

        if (r.statusCode() == 200 && outcome instanceof String s && OUTCOMES.contains(s)) {
            Optional<Wire> done = store.complete(id, s, ver, clr, clock.instant());
            done.ifPresent(d -> {
                registry.counter("wire.user.submissions", "outcome", s).increment();
                completionTimer(s).record(Duration.between(d.createdAt(), clock.instant()));
                log.atInfo().addKeyValue("transaction_id", id).addKeyValue("status", s)
                        .addKeyValue("attempts", d.attempts()).log("wire_completed");
            });
            return done.orElseGet(() -> superseded(w));
        }
        if (r.statusCode() == 503 || r.statusCode() >= 500 && r.statusCode() != 502) {
            // CLEARANCE_UNAVAILABLE or data_unavailable: transient, retry later with the same id
            return retryOrFail(w, "App 2 returned " + r.statusCode() + " " + body.getOrDefault("outcome", body.getOrDefault("error", "")));
        }
        // 400 / 401 / 502 (clearance refused the call): not fixed by retrying -> FAILED for an operator
        return failed(w, ver, clr, "App 2 returned " + r.statusCode() + " " + body.getOrDefault("message", body.getOrDefault("outcome", "")));
    }

    private Wire retryOrFail(Wire w, String error) {
        if (w.attempts() >= props.outbox().maxAttempts()) {
            return failed(w, null, null, error);
        }
        Instant now = clock.instant();
        Instant next = now.plus(props.outbox().baseBackoff().multipliedBy(1L << Math.min(w.attempts() - 1, 10)));
        Optional<Wire> queued = store.scheduleRetry(w, next, error, now);
        queued.ifPresent(q -> {
            registry.counter("wire.user.submissions", "outcome", WireModels.PENDING_RETRY).increment();
            log.atWarn().addKeyValue("error_category", "dependency").addKeyValue("transaction_id", w.transactionId())
                    .addKeyValue("attempts", w.attempts()).addKeyValue("next_attempt_at", next)
                    .addKeyValue("error", error).log("wire_pending_retry");
        });
        return queued.orElseGet(() -> superseded(w));
    }

    private Wire failed(Wire w, Map<String, Object> verification, Map<String, Object> clearance, String error) {
        Optional<Wire> done = store.fail(w, verification, clearance, error, clock.instant());
        done.ifPresent(d -> {
            registry.counter("wire.user.submissions", "outcome", WireModels.FAILED).increment();
            completionTimer(WireModels.FAILED).record(Duration.between(d.createdAt(), clock.instant()));
            log.atError().addKeyValue("error_category", "delivery").addKeyValue("transaction_id", w.transactionId())
                    .addKeyValue("attempts", w.attempts()).addKeyValue("error", error).log("wire_failed");
        });
        return done.orElseGet(() -> superseded(w));
    }

    /** A later attempt owns the wire or has already recorded its outcome: keep that and return it. */
    private Wire superseded(Wire w) {
        log.atInfo().addKeyValue("transaction_id", w.transactionId()).addKeyValue("attempt", w.attempts())
                .log("wire_result_ignored");
        return store.get(w.transactionId()).orElseThrow();
    }

    private static Map<String, Object> payload(Wire w) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("transaction_id", w.transactionId());
        p.put("customer_id", w.customerId());
        p.put("trans_amount", w.transAmount());
        p.put("currency", w.currency());
        p.put("location", Map.of("city", w.location().city(), "country", w.location().country()));
        p.put("timestamp", w.timestamp());
        p.put("submitted_by", w.submittedBy());
        return p;
    }

    Wire validate(CreateWire in, String submittedBy) {
        if (in == null) {
            throw new InvalidWireException("body must be a JSON object");
        }
        if (in.customerId() == null || in.customerId().isBlank()) {
            throw new InvalidWireException("customer_id is required");
        }
        if (in.customerId().trim().length() > InputLimits.MAX_CUSTOMER_ID) {
            throw new InvalidWireException("customer_id is too long");
        }
        if (in.transAmount() == null) {
            throw new InvalidWireException("trans_amount is required");
        }
        if (!InputLimits.isBounded(in.transAmount())) {
            throw new InvalidWireException("trans_amount is out of range");
        }
        if (in.location() == null || in.location().country() == null || !COUNTRY.matcher(in.location().country().trim()).matches()) {
            throw new InvalidWireException("location.country must be a 2-letter ISO code, e.g. CA");
        }
        if (in.timestamp() == null || in.timestamp().isBlank()) {
            throw new InvalidWireException("timestamp is required (ISO-8601 with offset, e.g. 2026-12-08T10:15:00-07:00)");
        }
        if (in.timestamp().trim().length() > InputLimits.MAX_TIMESTAMP) {
            throw new InvalidWireException("timestamp is too long");
        }
        try {
            OffsetDateTime.parse(in.timestamp().trim());
        } catch (DateTimeParseException e) {
            try {
                LocalDateTime.parse(in.timestamp().trim());
            } catch (DateTimeParseException e2) {
                throw new InvalidWireException("timestamp must be ISO-8601, e.g. 2026-12-08T10:15:00-07:00");
            }
        }
        String id = in.transactionId() == null || in.transactionId().isBlank() ? newId() : in.transactionId().trim();
        if (!ID.matcher(id).matches()) {
            throw new InvalidWireException("transaction_id may contain only letters, digits, '.', '_' and '-' (max 64)");
        }
        String currency = in.currency() == null || in.currency().isBlank() ? "CAD" : in.currency().trim().toUpperCase();
        String city = in.location().city() == null ? "" : in.location().city().trim();
        if (!InputLimits.isCurrencyCode(currency)) {
            throw new InvalidWireException("currency must be a 3-letter ISO code, e.g. CAD");
        }
        if (city.length() > InputLimits.MAX_CITY) {
            throw new InvalidWireException("location.city is too long");
        }
        Instant now = clock.instant();
        return new Wire(id, in.customerId().trim(), in.transAmount().setScale(2, RoundingMode.HALF_EVEN), currency,
                new Location(city, in.location().country().trim().toUpperCase()), in.timestamp().trim(),
                WireModels.RECEIVED, submittedBy, 0, now, now, null, null, null, null, region);
    }

    /** UWT-yyyyMMddHHmmss-XXXXXXXX: time-ordered and unique enough for a business key. */
    String newId() {
        byte[] b = new byte[4];
        RANDOM.nextBytes(b);
        return "UWT-" + ID_TIME.format(clock.instant()) + "-" + HexFormat.of().withUpperCase().formatHex(b);
    }
}
