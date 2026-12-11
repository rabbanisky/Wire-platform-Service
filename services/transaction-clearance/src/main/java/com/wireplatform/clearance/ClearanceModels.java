package com.wireplatform.clearance;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request and response shapes; JSON uses snake_case (spring.jackson.property-naming-strategy). */
public final class ClearanceModels {

    private ClearanceModels() {
    }

    public record ClearRequest(TransactionIn transaction, VerificationIn verification, String verifiedAt) {
    }

    public record TransactionIn(String transactionId, String customerId, BigDecimal transAmount, String currency,
                                Map<String, Object> location, String timestamp) {
    }

    public record VerificationIn(String decision, BigDecimal riskScore, List<Map<String, Object>> reasons) {
    }

    public record Check(String check, boolean passed, String detail) {
    }

    public record LedgerRecord(String transactionId, String customerId, BigDecimal amount, String currency,
                               String status, String rejectionCode, String settlementId, List<Check> checks,
                               Instant processedAt, String region) {
    }

    public record ClearResponse(String transactionId, String customerId, BigDecimal amount, String currency,
                                String status, String rejectionCode, String settlementId, List<Check> checks,
                                Instant processedAt, boolean idempotentReplay) {
        static ClearResponse of(LedgerRecord r, boolean replay) {
            return new ClearResponse(r.transactionId(), r.customerId(), r.amount(), r.currency(), r.status(),
                    r.rejectionCode(), r.settlementId(), r.checks(), r.processedAt(), replay);
        }
    }

    /** Malformed clearance payload -> HTTP 400 validation_error. */
    public static class PayloadException extends RuntimeException {
        public PayloadException(String message) {
            super(message);
        }
    }
}
