package com.wireplatform.verification;

import com.wireplatform.common.validation.InputLimits;
import com.wireplatform.verification.Models.Customer;
import com.wireplatform.verification.Models.Location;
import com.wireplatform.verification.Models.Reason;
import com.wireplatform.verification.Models.Txn;
import com.wireplatform.verification.Models.ValidationException;
import com.wireplatform.verification.Models.Verdict;
import com.wireplatform.verification.Models.WireInput;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Verification policy: location + time + amount -> risk score -> decision (port of rules.py). Pure functions.
 *
 * <pre>
 * Score >= decline_score, or any hard rule  -> DECLINE
 * Score >= review_score                      -> REVIEW   (held for an analyst; not sent to clearance)
 * Otherwise                                  -> APPROVE  (forwarded to the clearance service)
 * </pre>
 */
public final class VerificationPolicy {

    public static final String APPROVE = "APPROVE";
    public static final String REVIEW = "REVIEW";
    public static final String DECLINE = "DECLINE";

    static final int POINTS_OVER_CUSTOMER_LIMIT = 40;
    static final int POINTS_HIGH_UTILISATION = 15;
    static final int POINTS_FOREIGN_LOCATION = 25;
    static final int POINTS_OFF_HOURS = 20;

    private final VerificationProperties p;

    public VerificationPolicy(VerificationProperties properties) {
        this.p = properties;
    }

    /** A timestamp as written: local hour/minute from the text, and the instant if an offset was given. */
    record ParsedTime(int localHour, int localMinute, Instant instant) {
    }

    static ParsedTime parseTimestamp(String value) {
        if (value == null || value.isBlank()) {
            throw new ValidationException("timestamp must be an ISO-8601 string");
        }
        try {
            OffsetDateTime odt = OffsetDateTime.parse(value.trim());
            return new ParsedTime(odt.getHour(), odt.getMinute(), odt.toInstant());
        } catch (DateTimeParseException e) {
            try {
                LocalDateTime ldt = LocalDateTime.parse(value.trim());
                return new ParsedTime(ldt.getHour(), ldt.getMinute(), null);
            } catch (DateTimeParseException e2) {
                throw new ValidationException("timestamp must be ISO-8601, e.g. 2026-12-08T10:15:00-07:00");
            }
        }
    }

    public Txn validate(WireInput in) {
        if (in == null) {
            throw new ValidationException("body must be a JSON object");
        }
        if (in.customerId() == null || in.customerId().isBlank()) {
            throw new ValidationException("customer_id is required");
        }
        if (in.customerId().trim().length() > InputLimits.MAX_CUSTOMER_ID) {
            throw new ValidationException("customer_id is too long");
        }
        if (in.transAmount() == null) {
            throw new ValidationException("trans_amount must be a number");
        }
        if (!InputLimits.isBounded(in.transAmount())) {
            throw new ValidationException("trans_amount is out of range");
        }
        if (in.location() == null || in.location().country() == null || in.location().country().isBlank()) {
            throw new ValidationException("location.country is required (ISO 3166 alpha-2, e.g. CA)");
        }
        if (in.timestamp() != null && in.timestamp().trim().length() > InputLimits.MAX_TIMESTAMP) {
            throw new ValidationException("timestamp is too long");
        }
        parseTimestamp(in.timestamp());
        if (in.transactionId() != null && in.transactionId().trim().length() > 64) {
            throw new ValidationException("transaction_id is too long");
        }
        String id = in.transactionId() == null || in.transactionId().isBlank() ? null : in.transactionId().trim();
        String currency = in.currency() == null || in.currency().isBlank() ? "CAD" : in.currency().trim().toUpperCase();
        String city = in.location().city() == null ? "" : in.location().city().trim();
        if (!InputLimits.isCurrencyCode(currency)) {
            throw new ValidationException("currency must be a 3-letter ISO code, e.g. CAD");
        }
        if (city.length() > InputLimits.MAX_CITY) {
            throw new ValidationException("location.city is too long");
        }
        return new Txn(id, in.customerId().trim(), in.transAmount().setScale(2, RoundingMode.HALF_EVEN), currency,
                new Location(city, in.location().country().trim().toUpperCase()), in.timestamp());
    }

    /** True when the hour falls in the overnight window (default 22:00-06:00). */
    static boolean isOffHours(int hour, int start, int end) {
        return start > end ? hour >= start || hour < end : start <= hour && hour < end;
    }

    public Verdict evaluate(Customer customer, Txn txn, Instant now) {
        if (customer == null) {
            return new Verdict(DECLINE, 100, List.of(new Reason("UNKNOWN_CUSTOMER", "No customer profile found", 100, true)));
        }
        List<Reason> reasons = new ArrayList<>();
        BigDecimal amount = txn.transAmount();
        if (amount.signum() <= 0) {
            reasons.add(new Reason("INVALID_AMOUNT", "Amount must be greater than zero", 100, true));
        }
        if (amount.compareTo(p.hardLimit()) > 0) {
            reasons.add(new Reason("OVER_HARD_LIMIT",
                    "Amount exceeds the bank wire ceiling of " + whole(p.hardLimit()), 100, true));
        }

        // amount vs the customer's personal wire limit
        BigDecimal limit = customer.wireLimit();
        if (amount.compareTo(limit) > 0 && amount.compareTo(p.hardLimit()) <= 0) {
            reasons.add(new Reason("OVER_CUSTOMER_LIMIT",
                    "Amount exceeds this customer's wire limit of " + whole(limit), POINTS_OVER_CUSTOMER_LIMIT, false));
        } else if (amount.compareTo(limit.multiply(new BigDecimal("0.5"))) > 0 && amount.compareTo(limit) <= 0) {
            reasons.add(new Reason("HIGH_UTILISATION", "Amount is above 50% of the customer's wire limit",
                    POINTS_HIGH_UTILISATION, false));
        }

        // location
        String country = txn.location().country();
        if (p.highRiskSet().contains(country)) {
            reasons.add(new Reason("HIGH_RISK_COUNTRY", "Wire initiated from high-risk jurisdiction " + country, 100, true));
        } else if (!country.equals(customer.homeCountry().toUpperCase())) {
            reasons.add(new Reason("FOREIGN_LOCATION",
                    "Initiated from " + country + "; customer's home country is " + customer.homeCountry(),
                    POINTS_FOREIGN_LOCATION, false));
        }

        // time (local hour exactly as written in the timestamp)
        ParsedTime ts = parseTimestamp(txn.timestamp());
        if (ts.instant() != null && ts.instant().isAfter(now.plus(Duration.ofMinutes(5)))) {
            reasons.add(new Reason("FUTURE_TIMESTAMP", "Timestamp is in the future", 100, true));
        }
        if (isOffHours(ts.localHour(), p.offHoursStart(), p.offHoursEnd())) {
            reasons.add(new Reason("OFF_HOURS", "Initiated at %02d:%02d local time, outside normal hours"
                    .formatted(ts.localHour(), ts.localMinute()), POINTS_OFF_HOURS, false));
        }

        int score = Math.min(100, reasons.stream().mapToInt(Reason::points).sum());
        String decision;
        if (reasons.stream().anyMatch(Reason::hard) || score >= p.declineScore()) {
            decision = DECLINE;
        } else if (score >= p.reviewScore()) {
            decision = REVIEW;
        } else {
            decision = APPROVE;
        }
        if (reasons.isEmpty()) {
            reasons.add(new Reason("CLEAN", "Location, time and amount are within normal behaviour", 0, false));
        }
        return new Verdict(decision, score, List.copyOf(reasons));
    }

    private static String whole(BigDecimal v) {
        return String.format(Locale.ROOT, "%,.0f", v.setScale(0, RoundingMode.HALF_EVEN));
    }
}
