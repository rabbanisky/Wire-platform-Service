package com.wireplatform.verification;

import com.wireplatform.common.validation.InputLimits;
import com.wireplatform.verification.ClearanceClient.ClearanceUnavailable;
import com.wireplatform.verification.Models.Customer;
import com.wireplatform.verification.Models.DataUnavailableException;
import com.wireplatform.verification.Models.PublicCustomer;
import com.wireplatform.verification.Models.SimulatedTxn;
import com.wireplatform.verification.Models.SubmitResponse;
import com.wireplatform.verification.Models.Txn;
import com.wireplatform.verification.Models.ValidationException;
import com.wireplatform.verification.Models.Verdict;
import com.wireplatform.verification.Models.VerifyResponse;
import com.wireplatform.verification.Models.WireInput;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Verification API and analyst console (port of customer_verification/app.py).
 *
 * <p>/api/v1/* is used by the console in the browser (behind IAP in GKE). /internal/v1/* is the same logic for
 * user-wire-transaction (App 1) and requires an HMAC signature.
 */
@RestController
public class VerificationController {

    private static final Logger log = LoggerFactory.getLogger(VerificationController.class);

    private final WireRepository repo;
    private final ClearanceClient clearance;
    private final VerificationPolicy policy;
    private final MeterRegistry registry;
    private final Clock clock;
    private final DistributionSummary riskScore;

    public VerificationController(WireRepository repo, ClearanceClient clearance, VerificationProperties props,
                                  MeterRegistry registry, Clock clock) {
        this.repo = repo;
        this.clearance = clearance;
        this.policy = new VerificationPolicy(props);
        this.registry = registry;
        this.clock = clock;
        this.riskScore = DistributionSummary.builder("wire.risk.score").description("Risk score distribution")
                .serviceLevelObjectives(10, 20, 30, 50, 70, 100).register(registry);
    }

    private record Run(Txn txn, Customer customer, Verdict verdict) {
    }

    private Run runVerification(WireInput raw) {
        Txn txn = policy.validate(raw);
        if (txn.transactionId() == null) {
            byte[] b = new byte[6];
            ThreadLocalRandom.current().nextBytes(b);
            txn = txn.withId("TX-" + HexFormat.of().withUpperCase().formatHex(b));
        }
        Customer customer = repo.customer(txn.customerId());
        Instant now = clock.instant();
        Verdict v = policy.evaluate(customer, txn, now);
        registry.counter("wire.verification.decisions", "decision", v.decision()).increment();
        riskScore.record(v.riskScore());
        repo.saveVerification(txn, v, now);
        log.atInfo().addKeyValue("transaction_id", txn.transactionId()).addKeyValue("customer_id", txn.customerId())
                .addKeyValue("decision", v.decision()).addKeyValue("risk_score", v.riskScore())
                .addKeyValue("country", txn.location().country())
                .addKeyValue("reason_codes", v.reasons().stream().map(Models.Reason::code).toList())
                .log("verification_decision");
        return new Run(txn, customer, v);
    }

    // ------------------------------------------------------------------ UI + reference data
    @GetMapping("/")
    public ResponseEntity<Resource> index() {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(new ClassPathResource("ui/index.html"));
    }

    @GetMapping("/api/v1/customers")
    public List<PublicCustomer> customers() {
        return repo.customers().stream().map(PublicCustomer::of).toList();
    }

    @GetMapping("/api/v1/simulated-transactions")
    public List<SimulatedTxn> simulated() {
        return repo.simulated();
    }

    // ------------------------------------------------------------------ verification only
    @PostMapping("/api/v1/verify")
    public VerifyResponse verify(@RequestBody(required = false) WireInput raw) {
        Run r = runVerification(raw);
        return new VerifyResponse(r.txn(), PublicCustomer.of(r.customer()), r.verdict());
    }

    // ------------------------------------------------------------------ verify + clear
    @PostMapping({"/api/v1/transactions", "/internal/v1/transactions"})
    public ResponseEntity<SubmitResponse> submit(@RequestBody(required = false) WireInput raw) {
        Run r = runVerification(raw);
        PublicCustomer pc = PublicCustomer.of(r.customer());
        String decision = r.verdict().decision();
        if (!VerificationPolicy.APPROVE.equals(decision)) {
            String outcome = VerificationPolicy.REVIEW.equals(decision) ? "HELD_FOR_REVIEW" : "DECLINED";
            outcome(outcome);
            return ResponseEntity.ok(new SubmitResponse(r.txn(), pc, r.verdict(), null, outcome, null));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("transaction", r.txn());
        body.put("verification", r.verdict());
        body.put("verified_at", clock.instant().toString());
        ClearanceClient.Response resp;
        try {
            resp = clearance.clear(body);
        } catch (ClearanceUnavailable e) {
            outcome("CLEARANCE_UNAVAILABLE");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new SubmitResponse(r.txn(), pc, r.verdict(), null, "CLEARANCE_UNAVAILABLE", e.getMessage()));
        }
        if (resp.statusCode() >= 400) {
            outcome("CLEARANCE_ERROR");
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(new SubmitResponse(r.txn(), pc, r.verdict(), resp.body(), "CLEARANCE_ERROR", null));
        }
        String outcome = String.valueOf(resp.body().getOrDefault("status", "UNKNOWN")); // SETTLED | REJECTED
        outcome(outcome);
        return ResponseEntity.ok(new SubmitResponse(r.txn(), pc, r.verdict(), resp.body(), outcome, null));
    }

    private void outcome(String outcome) {
        registry.counter("wire.end.to.end.outcomes", "outcome", outcome).increment();
    }

    @GetMapping("/api/v1/ledger")
    public ResponseEntity<Object> ledger(@RequestParam(defaultValue = "25") int limit) {
        try {
            ClearanceClient.Response resp = clearance.ledger(limit);
            Object body = resp.body().containsKey("items") && resp.body().size() == 1 ? resp.body().get("items") : resp.body();
            return ResponseEntity.status(resp.statusCode()).body(body);
        } catch (ClearanceUnavailable e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "clearance_unavailable", "message", e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ admin import (HMAC-protected)
    @PostMapping("/internal/v1/customers/import")
    public Map<String, Object> importCustomers(@RequestBody List<Customer> customers) {
        for (Customer c : customers) {
            if (c.customerId() == null || c.customerId().isBlank() || c.wireLimit() == null
                    || c.homeCountry() == null || c.homeCountry().isBlank()) {
                throw new ValidationException("each customer needs customer_id, home_country and wire_limit");
            }
            if (!InputLimits.isBounded(c.wireLimit())) {
                throw new ValidationException("wire_limit is out of range");
            }
        }
        customers.forEach(repo::upsertCustomer);
        log.atInfo().addKeyValue("count", customers.size()).log("customers_imported");
        return Map.of("imported", customers.size());
    }

    // ------------------------------------------------------------------ errors
    @ExceptionHandler(ValidationException.class)
    ResponseEntity<Map<String, String>> validation(ValidationException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "validation_error", "message", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "validation_error",
                "message", "body must be a JSON object with the expected field types"));
    }

    /** Fail closed: no decision is made without the customer profile. */
    @ExceptionHandler(DataUnavailableException.class)
    ResponseEntity<Map<String, String>> dataUnavailable(DataUnavailableException e) {
        registry.counter("customer.data.unavailable").increment();
        log.atError().addKeyValue("error_category", "database").addKeyValue("error", e.getMessage())
                .log("customer_data_unavailable");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "data_unavailable", "message", "Customer data is temporarily unavailable"));
    }
}
