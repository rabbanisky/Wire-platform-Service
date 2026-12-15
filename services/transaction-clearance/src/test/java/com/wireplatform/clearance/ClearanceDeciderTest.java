package com.wireplatform.clearance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.wireplatform.clearance.ClearanceModels.TransactionIn;
import com.wireplatform.clearance.ClearanceModels.VerificationIn;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ClearanceDeciderTest {

    private final ClearanceDecider decider = new ClearanceDecider(ClearanceProperties.defaults("s"));

    private static TransactionIn txn(String amount) {
        return new TransactionIn("T-1", "C1", new BigDecimal(amount), "CAD", Map.of("country", "CA"), "2026-12-08T10:00:00-07:00");
    }

    private static VerificationIn approve(int risk) {
        return new VerificationIn("APPROVE", BigDecimal.valueOf(risk), List.of());
    }

    @Test
    void oversizedNumbersAreRefusedBeforeAnyArithmetic() {
        var huge = new ClearanceModels.ClearRequest(txn("1e10000000"), approve(0), null);
        assertThatThrownBy(() -> ClearanceDecider.validate(huge))
                .isInstanceOf(ClearanceModels.PayloadException.class).hasMessageContaining("in range");
        var hugeRisk = new ClearanceModels.ClearRequest(txn("1"),
                new VerificationIn("APPROVE", new BigDecimal("1e10000000"), List.of()), null);
        assertThatThrownBy(() -> ClearanceDecider.validate(hugeRisk)).isInstanceOf(ClearanceModels.PayloadException.class);
    }

    @Test
    void cleanWireSettles() {
        var d = decider.decide(txn("2500"), approve(0), List.of());
        assertThat(d.status()).isEqualTo("SETTLED");
        assertThat(d.rejectionCode()).isNull();
        assertThat(d.checks()).hasSize(4).allMatch(ClearanceModels.Check::passed);
    }

    @Test
    void upstreamMustBeApproveBelowThirty() {
        assertThat(decider.decide(txn("100"), approve(30), List.of()).rejectionCode()).isEqualTo("UPSTREAM_APPROVED");
        assertThat(decider.decide(txn("100"), new VerificationIn("REVIEW", BigDecimal.TEN, List.of()), List.of())
                .rejectionCode()).isEqualTo("UPSTREAM_APPROVED");
        assertThat(decider.decide(txn("100"), approve(29), List.of()).status()).isEqualTo("SETTLED");
    }

    @Test
    void amountMustBePositiveAndUnderCeiling() {
        assertThat(decider.decide(txn("0"), approve(0), List.of()).rejectionCode()).isEqualTo("AMOUNT_SANE");
        assertThat(decider.decide(txn("50000.01"), approve(0), List.of()).rejectionCode()).isEqualTo("AMOUNT_SANE");
        assertThat(decider.decide(txn("50000"), approve(0), List.of()).status()).isEqualTo("SETTLED");
    }

    @Test
    void dailyCapIncludesThisWire() {
        var recent = List.of(new BigDecimal("50000"), new BigDecimal("40000"));
        assertThat(decider.decide(txn("10000"), approve(0), recent).status()).isEqualTo("SETTLED");
        assertThat(decider.decide(txn("10000.01"), approve(0), recent).rejectionCode()).isEqualTo("DAILY_CAP");
    }

    @Test
    void thirdNearTenThousandWireIsStructuring() {
        var two = List.of(new BigDecimal("9500"), new BigDecimal("9800"));
        var d = decider.decide(txn("9900"), approve(0), two);
        assertThat(d.rejectionCode()).isEqualTo("NO_STRUCTURING");
        assertThat(d.checks().get(3).detail()).isEqualTo("3 wires between 8,000 and 9,999.99 in 24h (limit 2)");
        // out-of-band amount is never structuring
        assertThat(decider.decide(txn("10000"), approve(0), two).status()).isEqualTo("SETTLED");
        assertThat(decider.decide(txn("9900"), approve(0), List.of(new BigDecimal("9500"))).status()).isEqualTo("SETTLED");
    }

    @Test
    void firstFailingCheckIsTheCodeButAllRun() {
        var d = decider.decide(txn("60000"), new VerificationIn("DECLINE", BigDecimal.valueOf(100), List.of()), List.of());
        assertThat(d.rejectionCode()).isEqualTo("UPSTREAM_APPROVED");
        assertThat(d.checks()).extracting(ClearanceModels.Check::check)
                .containsExactly("UPSTREAM_APPROVED", "AMOUNT_SANE", "DAILY_CAP", "NO_STRUCTURING");
    }
}
