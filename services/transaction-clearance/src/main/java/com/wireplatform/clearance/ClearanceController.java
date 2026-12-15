package com.wireplatform.clearance;

import com.mongodb.MongoException;
import com.wireplatform.clearance.ClearanceModels.ClearRequest;
import com.wireplatform.clearance.ClearanceModels.ClearResponse;
import com.wireplatform.clearance.ClearanceModels.LedgerRecord;
import com.wireplatform.clearance.ClearanceModels.PayloadException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ClearanceController {

    private static final Logger log = LoggerFactory.getLogger(ClearanceController.class);

    private static final Set<String> CURRENCY_LABELS = Set.of("CAD", "USD", "EUR", "GBP");

    private final LedgerStore store;
    private final MeterRegistry registry;
    private final Counter replays;

    public ClearanceController(LedgerStore store, MeterRegistry registry) {
        this.store = store;
        this.registry = registry;
        this.replays = Counter.builder("wire.clearance.idempotent.replays").description("Duplicate requests served")
                .register(registry);
    }

    /** Currency arrives as free text; a metric label must have a fixed set of values. */
    static String currencyLabel(String currency) {
        return currency != null && CURRENCY_LABELS.contains(currency) ? currency : "other";
    }

    @PostMapping("/api/v1/clear")
    public ClearResponse clear(@RequestBody(required = false) ClearRequest request) {
        ClearanceDecider.validate(request);
        LedgerStore.Outcome out = store.process(request.transaction(), request.verification());
        LedgerRecord r = out.record();
        if (out.replayed()) {
            replays.increment();
        } else {
            registry.counter("wire.clearance.results", "status", r.status(),
                    "rejection_code", r.rejectionCode() == null ? "none" : r.rejectionCode()).increment();
            if (ClearanceDecider.SETTLED.equals(r.status())) {
                registry.counter("wire.settled.amount", "currency", currencyLabel(r.currency())).increment(r.amount().doubleValue());
            }
            log.atInfo().addKeyValue("transaction_id", r.transactionId()).addKeyValue("customer_id", r.customerId())
                    .addKeyValue("status", r.status()).addKeyValue("rejection_code", r.rejectionCode())
                    .addKeyValue("settlement_id", r.settlementId()).log("clearance_result");
        }
        return ClearResponse.of(r, out.replayed());
    }

    @GetMapping("/api/v1/transactions/{id}")
    public ResponseEntity<?> transaction(@PathVariable String id) {
        return store.get(id).<ResponseEntity<?>>map(r -> ResponseEntity.ok(ClearResponse.of(r, false)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "not_found", "message", "Unknown transaction")));
    }

    @GetMapping("/api/v1/ledger")
    public List<ClearResponse> ledger(@RequestParam(defaultValue = "25") int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return store.latest(n).stream().map(r -> ClearResponse.of(r, false)).toList();
    }

    @ExceptionHandler({PayloadException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, String>> badRequest(Exception e) {
        String msg = e instanceof PayloadException ? e.getMessage() : "body must be valid JSON with the expected types";
        return ResponseEntity.badRequest().body(Map.of("error", "validation_error", "message", msg));
    }

    @ExceptionHandler(MongoException.class)
    ResponseEntity<Map<String, String>> dataUnavailable(MongoException e) {
        log.atError().addKeyValue("error_category", "database").addKeyValue("error", e.toString())
                .log("ledger_unavailable");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "data_unavailable", "message", "Ledger is temporarily unavailable"));
    }
}
