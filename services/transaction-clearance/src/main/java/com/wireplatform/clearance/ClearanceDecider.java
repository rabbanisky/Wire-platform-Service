package com.wireplatform.clearance;

import com.wireplatform.common.validation.InputLimits;
import com.wireplatform.clearance.ClearanceModels.Check;
import com.wireplatform.clearance.ClearanceModels.PayloadException;
import com.wireplatform.clearance.ClearanceModels.TransactionIn;
import com.wireplatform.clearance.ClearanceModels.VerificationIn;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The second, independent line of defence (port of engine.py). Pure: no I/O, so every rule is unit-testable.
 * A wire is settled only if all four checks pass; every check runs and the first failure is the code.
 */
public final class ClearanceDecider {

    public static final String SETTLED = "SETTLED";
    public static final String REJECTED = "REJECTED";

    private final ClearanceProperties p;

    public ClearanceDecider(ClearanceProperties properties) {
        this.p = properties;
    }

    public record Decision(String status, String rejectionCode, List<Check> checks) {
    }

    public static void validate(ClearanceModels.ClearRequest req) {
        if (req == null) {
            throw new PayloadException("body must be a JSON object");
        }
        TransactionIn t = req.transaction();
        VerificationIn v = req.verification();
        if (t == null || v == null) {
            throw new PayloadException("'transaction' and 'verification' objects are required");
        }
        if (t.transactionId() == null || t.transactionId().isBlank()) {
            throw new PayloadException("transaction.transaction_id is required");
        }
        if (t.customerId() == null || t.customerId().isBlank()) {
            throw new PayloadException("transaction.customer_id is required");
        }
        if (t.transAmount() == null) {
            throw new PayloadException("transaction.trans_amount must be a number");
        }
        if (v.decision() == null || v.riskScore() == null) {
            throw new PayloadException("verification.decision and verification.risk_score are required");
        }
        if (!InputLimits.isBounded(t.transAmount()) || !InputLimits.isBounded(v.riskScore())) {
            throw new PayloadException("transaction.trans_amount and verification.risk_score must be in range");
        }
        if (t.transactionId().length() > 64 || t.customerId().length() > InputLimits.MAX_CUSTOMER_ID) {
            throw new PayloadException("transaction_id and customer_id may be at most 64 characters");
        }
        if (t.currency() != null && !InputLimits.isCurrencyCode(t.currency())) {
            throw new PayloadException("transaction.currency must be a 3-letter ISO code");
        }
    }

    /**
     * @param recentSettled amounts this customer settled inside the rolling window (this wire excluded)
     */
    public Decision decide(TransactionIn txn, VerificationIn ver, List<BigDecimal> recentSettled) {
        List<Check> checks = new ArrayList<>();
        String[] failed = {null};
        BigDecimal amount = txn.transAmount();

        add(checks, failed, "UPSTREAM_APPROVED",
                "APPROVE".equals(ver.decision()) && ver.riskScore().compareTo(BigDecimal.valueOf(p.maxUpstreamRisk())) < 0,
                "verification=%s risk=%s (needs APPROVE and < %d)".formatted(ver.decision(),
                        ver.riskScore().stripTrailingZeros().toPlainString(), p.maxUpstreamRisk()));

        add(checks, failed, "AMOUNT_SANE",
                amount.signum() > 0 && amount.compareTo(p.hardLimit()) <= 0,
                "amount %s must be > 0 and <= %s".formatted(money(amount), whole(p.hardLimit())));

        BigDecimal total = recentSettled.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        add(checks, failed, "DAILY_CAP",
                total.add(amount).compareTo(p.dailyCap()) <= 0,
                "24h cleared %s + %s vs cap %s".formatted(money(total), money(amount), whole(p.dailyCap())));

        long bandCount = recentSettled.stream().filter(this::inBand).count() + (inBand(amount) ? 1 : 0);
        add(checks, failed, "NO_STRUCTURING",
                !(inBand(amount) && bandCount >= p.structuringCount()),
                "%d wires between %s and %s in 24h (limit %d)".formatted(bandCount, whole(p.structuringLow()),
                        money(p.structuringHigh()), p.structuringCount() - 1));

        return new Decision(failed[0] == null ? SETTLED : REJECTED, failed[0], List.copyOf(checks));
    }

    private boolean inBand(BigDecimal a) {
        return a.compareTo(p.structuringLow()) >= 0 && a.compareTo(p.structuringHigh()) <= 0;
    }

    private static void add(List<Check> checks, String[] failed, String code, boolean passed, String detail) {
        checks.add(new Check(code, passed, detail));
        if (!passed && failed[0] == null) {
            failed[0] = code;
        }
    }

    static String money(BigDecimal v) {
        return String.format(Locale.ROOT, "%,.2f", v.setScale(2, RoundingMode.HALF_UP));
    }

    static String whole(BigDecimal v) {
        return String.format(Locale.ROOT, "%,.0f", v.setScale(0, RoundingMode.HALF_UP));
    }
}
