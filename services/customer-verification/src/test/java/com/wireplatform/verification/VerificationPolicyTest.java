package com.wireplatform.verification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.wireplatform.verification.Models.Customer;
import com.wireplatform.verification.Models.Location;
import com.wireplatform.verification.Models.Reason;
import com.wireplatform.verification.Models.ValidationException;
import com.wireplatform.verification.Models.Verdict;
import com.wireplatform.verification.Models.WireInput;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Same boundaries as the Python tests/test_rules.py. */
class VerificationPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-09T00:00:00Z");
    private final VerificationPolicy policy = new VerificationPolicy(VerificationProperties.defaults());
    private final Customer calgary = new Customer("C1", "Test", "addr", "000-100-101", "Calgary", "CA", new BigDecimal("10000"));

    private Verdict eval(String amount, String country, String ts) {
        var txn = policy.validate(new WireInput("T", "C1", new BigDecimal(amount), null, new Location("X", country), ts, null));
        return policy.evaluate(calgary, txn, NOW);
    }

    private static java.util.List<String> codes(Verdict v) {
        return v.reasons().stream().map(Reason::code).toList();
    }

    @Test
    void cleanDomesticDaytimeWireIsApproved() {
        Verdict v = eval("2500", "CA", "2026-12-08T10:15:00-07:00");
        assertThat(v.decision()).isEqualTo("APPROVE");
        assertThat(v.riskScore()).isZero();
        assertThat(codes(v)).containsExactly("CLEAN");
    }

    @Test
    void customerLimitBoundaries() {
        assertThat(codes(eval("5000", "CA", "2026-12-08T10:00:00-07:00"))).containsExactly("CLEAN");            // exactly 50%
        assertThat(eval("5000.01", "CA", "2026-12-08T10:00:00-07:00").riskScore()).isEqualTo(15);             // > 50%
        assertThat(eval("10000", "CA", "2026-12-08T10:00:00-07:00").riskScore()).isEqualTo(15);               // == limit
        Verdict over = eval("10000.01", "CA", "2026-12-08T10:00:00-07:00");
        assertThat(over.riskScore()).isEqualTo(40);
        assertThat(over.decision()).isEqualTo("REVIEW");
    }

    @Test
    void foreignAtNightIsReviewAndForeignOverLimitAtNightIsDecline() {
        Verdict v = eval("100", "AE", "2026-12-08T03:20:00+04:00");
        assertThat(codes(v)).containsExactly("FOREIGN_LOCATION", "OFF_HOURS");
        assertThat(v.riskScore()).isEqualTo(45);
        assertThat(v.decision()).isEqualTo("REVIEW");
        assertThat(v.reasons().get(1).message()).isEqualTo("Initiated at 03:20 local time, outside normal hours");
        Verdict d = eval("10000.01", "AE", "2026-12-08T23:00:00+04:00");
        assertThat(d.riskScore()).isEqualTo(85);
        assertThat(d.decision()).isEqualTo("DECLINE");
    }

    @Test
    void offHoursWindowEdges() {
        assertThat(VerificationPolicy.isOffHours(22, 22, 6)).isTrue();
        assertThat(VerificationPolicy.isOffHours(5, 22, 6)).isTrue();
        assertThat(VerificationPolicy.isOffHours(6, 22, 6)).isFalse();
        assertThat(VerificationPolicy.isOffHours(21, 22, 6)).isFalse();
    }

    @Test
    void hardRulesDecline() {
        assertThat(eval("100", "KP", "2026-12-08T12:00:00+09:00").decision()).isEqualTo("DECLINE");
        assertThat(codes(eval("50000.01", "CA", "2026-12-08T10:00:00-07:00"))).contains("OVER_HARD_LIMIT");
        assertThat(codes(eval("0", "CA", "2026-12-08T10:00:00-07:00"))).contains("INVALID_AMOUNT");
        assertThat(codes(eval("100", "CA", "2026-12-10T10:00:00-07:00"))).contains("FUTURE_TIMESTAMP");
        assertThat(policy.evaluate(null, policy.validate(new WireInput(null, "C9", BigDecimal.ONE, null,
                new Location("", "CA"), "2026-12-08T10:00:00-07:00", null)), NOW).decision()).isEqualTo("DECLINE");
    }

    @Test
    void naiveTimestampUsesHourAsWrittenAndNeverCountsAsFuture() {
        Verdict v = eval("100", "CA", "2030-01-01T23:30:00");
        assertThat(codes(v)).containsExactly("OFF_HOURS");
    }

    @Test
    void validationErrors() {
        assertThatThrownBy(() -> policy.validate(null)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> policy.validate(new WireInput(null, " ", BigDecimal.ONE, null, new Location("", "CA"),
                "2026-12-08T10:00:00Z", null))).hasMessageContaining("customer_id");
        assertThatThrownBy(() -> policy.validate(new WireInput(null, "C1", null, null, new Location("", "CA"),
                "2026-12-08T10:00:00Z", null))).hasMessageContaining("trans_amount");
        assertThatThrownBy(() -> policy.validate(new WireInput(null, "C1", BigDecimal.ONE, null, new Location("", ""),
                "2026-12-08T10:00:00Z", null))).hasMessageContaining("location.country");
        assertThatThrownBy(() -> policy.validate(new WireInput(null, "C1", BigDecimal.ONE, null, new Location("", "CA"),
                "yesterday", null))).hasMessageContaining("ISO-8601");
    }

    @Test
    void oversizedValuesAreRejected() {
        var here = new Location("", "CA");
        String ts = "2026-12-08T10:00:00Z";
        assertThatThrownBy(() -> policy.validate(new WireInput(null, "C1", new BigDecimal("1e10000000"), null, here, ts, null)))
                .isInstanceOf(ValidationException.class).hasMessageContaining("trans_amount");
        assertThatThrownBy(() -> policy.validate(new WireInput(null, "C".repeat(65), BigDecimal.ONE, null, here, ts, null)))
                .hasMessageContaining("customer_id");
        assertThatThrownBy(() -> policy.validate(new WireInput("T".repeat(65), "C1", BigDecimal.ONE, null, here, ts, null)))
                .hasMessageContaining("transaction_id");
        assertThatThrownBy(() -> policy.validate(new WireInput(null, "C1", BigDecimal.ONE, "DOLLARS", here, ts, null)))
                .hasMessageContaining("currency");
    }

    @Test
    void normalisation() {
        var t = policy.validate(new WireInput(" T-9 ", " C1 ", new BigDecimal("12.345"), "usd",
                new Location(" Calgary ", "ca"), "2026-12-08T10:00:00Z", null));
        assertThat(t.transactionId()).isEqualTo("T-9");
        assertThat(t.customerId()).isEqualTo("C1");
        assertThat(t.transAmount()).isEqualByComparingTo("12.34");
        assertThat(t.currency()).isEqualTo("USD");
        assertThat(t.location()).isEqualTo(new Location("Calgary", "CA"));
    }

    @Test
    void sinIsMasked() {
        assertThat(Models.PublicCustomer.maskSin("000-100-101")).isEqualTo("***-***-101");
        assertThat(Models.PublicCustomer.maskSin("1")).isEqualTo("***");
    }
}
