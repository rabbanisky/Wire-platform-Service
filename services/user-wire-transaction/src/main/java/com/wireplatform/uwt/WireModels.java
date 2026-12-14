package com.wireplatform.uwt;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** API shapes of App 1 (JSON is snake_case). */
public final class WireModels {

    private WireModels() {
    }

    public static final String RECEIVED = "RECEIVED";
    public static final String SUBMITTED = "SUBMITTED";
    public static final String PENDING_RETRY = "PENDING_RETRY";
    public static final String SETTLED = "SETTLED";
    public static final String REJECTED = "REJECTED";
    public static final String HELD_FOR_REVIEW = "HELD_FOR_REVIEW";
    public static final String DECLINED = "DECLINED";
    public static final String FAILED = "FAILED";

    public static final List<String> TERMINAL = List.of(SETTLED, REJECTED, HELD_FOR_REVIEW, DECLINED, FAILED);

    public record Location(String city, String country) {
    }

    /** What the user submits from the UI. transaction_id is optional (an idempotency key). */
    public record CreateWire(String transactionId, String customerId, BigDecimal transAmount, String currency,
                             Location location, String timestamp) {
    }

    /** A wire as stored in user-wire-transaction.wire_transactions and shown to the user. */
    public record Wire(String transactionId, String customerId, BigDecimal transAmount, String currency,
                       Location location, String timestamp, String status, String submittedBy, int attempts,
                       Instant createdAt, Instant updatedAt, Instant nextAttemptAt, String lastError,
                       Map<String, Object> verification, Map<String, Object> clearance, String region) {
    }

    /** The transaction id belongs to a wire with different content. */
    public static class TransactionIdConflictException extends RuntimeException {
        public TransactionIdConflictException(String message) {
            super(message);
        }
    }

    public static class InvalidWireException extends RuntimeException {
        public InvalidWireException(String message) {
            super(message);
        }
    }
}
