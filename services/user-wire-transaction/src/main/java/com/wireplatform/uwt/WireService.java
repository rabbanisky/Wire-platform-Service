package com.wireplatform.uwt;

import com.wireplatform.uwt.WireModels.CreateWire;
import com.wireplatform.uwt.WireModels.InvalidWireException;
import com.wireplatform.uwt.WireModels.Location;
import com.wireplatform.uwt.WireModels.Wire;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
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
    }

    public record Created(Wire wire, boolean existing) {
    }

    /** Saves the wire first (so nothing is lost), then tries to deliver it once. */
    public Created create(CreateWire in, String submittedBy) {
        Wire w = validate(in, submittedBy);
        Optional<Wire> inserted = store.insertReceived(w);
        if (inserted.isEmpty()) {
            return new Created(store.get(w.transactionId()).orElseThrow(), true);
        }
        log.info("wire_received transaction_id={} customer_id={} amount={} submitted_by={}",
                w.transactionId(), w.customerId(), w.transAmount(), submittedBy);
        return new Created(deliver(w.transactionId()), false);
    }

    /** One delivery attempt. Used by create() and by the outbox. */
    public Wire deliver(String id) {
        Instant now = clock.instant();
        Optional<Wire> claimed = store.claimForSubmit(id, now);
        if (claimed.isEmpty()) {
            return store.get(id).orElseThrow(); // already terminal
        }
        Wire w = claimed.get();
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
            Wire done = store.finish(id, s, ver, clr, null, clock.instant());
            registry.counter("wire.user.submissions", "outcome", s).increment();
            log.info("wire_completed transaction_id={} status={} attempts={}", id, s, done.attempts());
            return done;
        }
        if (r.statusCode() == 503 || r.statusCode() >= 500 && r.statusCode() != 502) {
            // CLEARANCE_UNAVAILABLE or data_unavailable: transient, retry later with the same id
            return retryOrFail(w, "App 2 returned " + r.statusCode() + " " + body.getOrDefault("outcome", body.getOrDefault("error", "")));
        }
        // 400 / 401 / 502 (clearance refused the call): not fixed by retrying -> FAILED for an operator
        String err = "App 2 returned " + r.statusCode() + " " + body.getOrDefault("message", body.getOrDefault("outcome", ""));
        registry.counter("wire.user.submissions", "outcome", WireModels.FAILED).increment();
        log.error("wire_failed transaction_id={} error={}", id, err);
        return store.finish(id, WireModels.FAILED, ver, clr, err, clock.instant());
    }

    private Wire retryOrFail(Wire w, String error) {
        Instant now = clock.instant();
        if (w.attempts() >= props.outbox().maxAttempts()) {
            registry.counter("wire.user.submissions", "outcome", WireModels.FAILED).increment();
            log.error("wire_failed transaction_id={} attempts={} error={}", w.transactionId(), w.attempts(), error);
            return store.finish(w.transactionId(), WireModels.FAILED, null, null, error, now);
        }
        Instant next = now.plus(props.outbox().baseBackoff().multipliedBy(1L << Math.min(w.attempts() - 1, 10)));
        registry.counter("wire.user.submissions", "outcome", WireModels.PENDING_RETRY).increment();
        log.warn("wire_pending_retry transaction_id={} attempts={} next_attempt_at={} error={}",
                w.transactionId(), w.attempts(), next, error);
        return store.scheduleRetry(w.transactionId(), next, error, now);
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
        if (in.transAmount() == null) {
            throw new InvalidWireException("trans_amount is required");
        }
        if (in.location() == null || in.location().country() == null || !COUNTRY.matcher(in.location().country().trim()).matches()) {
            throw new InvalidWireException("location.country must be a 2-letter ISO code, e.g. CA");
        }
        if (in.timestamp() == null || in.timestamp().isBlank()) {
            throw new InvalidWireException("timestamp is required (ISO-8601 with offset, e.g. 2026-12-08T10:15:00-07:00)");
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
