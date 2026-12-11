package com.wireplatform.verification;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** API shapes; JSON is snake_case. */
public final class Models {

    private Models() {
    }

    public record Location(String city, String country) {
    }

    /** Raw wire as sent by App 1 or the console. Unknown fields (e.g. "scenario") are ignored. */
    public record WireInput(String transactionId, String customerId, BigDecimal transAmount, String currency,
                            Location location, String timestamp, String submittedBy) {
    }

    /** Validated, normalised wire (port of rules.validate_transaction). */
    public record Txn(String transactionId, String customerId, BigDecimal transAmount, String currency,
                      Location location, String timestamp) {
        Txn withId(String id) {
            return new Txn(id, customerId, transAmount, currency, location, timestamp);
        }
    }

    public record Reason(String code, String message, int points, @JsonIgnore boolean hard) {
    }

    public record Verdict(String decision, int riskScore, List<Reason> reasons) {
    }

    public record Customer(String customerId, String name, String address, String sin, String homeCity,
                           String homeCountry, BigDecimal wireLimit) {
    }

    /** Customer safe to return/log: the SIN is always masked. */
    public record PublicCustomer(String customerId, String name, String address, String homeCity,
                                 String homeCountry, BigDecimal wireLimit, String sinMasked) {
        static PublicCustomer of(Customer c) {
            return c == null ? null : new PublicCustomer(c.customerId(), c.name(), c.address(), c.homeCity(),
                    c.homeCountry(), c.wireLimit(), maskSin(c.sin()));
        }

        static String maskSin(String sin) {
            String digits = sin == null ? "" : sin.replaceAll("\\D", "");
            return digits.length() >= 3 ? "***-***-" + digits.substring(digits.length() - 3) : "***";
        }
    }

    public record SimulatedTxn(String transactionId, String customerId, BigDecimal transAmount, String currency,
                               Location location, String timestamp, String scenario) {
    }

    /** POST /api/v1/verify response. */
    public record VerifyResponse(Txn transaction, PublicCustomer customer, Verdict verification) {
    }

    /** POST /api/v1/transactions response (verify + clear). clearance is the raw clearance body. */
    public record SubmitResponse(Txn transaction, PublicCustomer customer, Verdict verification,
                                 Map<String, Object> clearance, String outcome, String error) {
    }

    public static class ValidationException extends RuntimeException {
        public ValidationException(String message) {
            super(message);
        }
    }

    /** The customer data store could not be reached. Mapped to HTTP 503, never to a decision. */
    public static class DataUnavailableException extends RuntimeException {
        public DataUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
