package com.wireplatform.uwt;

import com.mongodb.MongoException;
import com.wireplatform.uwt.WireModels.CreateWire;
import com.wireplatform.uwt.WireModels.InvalidWireException;
import com.wireplatform.uwt.WireModels.TransactionIdConflictException;
import com.wireplatform.uwt.WireModels.Wire;
import java.util.List;
import java.util.Map;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API behind the App 1 UI (static/index.html). */
@RestController
public class WireController {

    private static final Logger log = LoggerFactory.getLogger(WireController.class);
    /** Set by IAP in GKE ("accounts.google.com:user@example.com"); absent locally. */
    static final String IAP_EMAIL_HEADER = "X-Goog-Authenticated-User-Email";

    private final WireService service;
    private final WireStore store;
    private final VerificationClient verification;

    public WireController(WireService service, WireStore store, VerificationClient verification) {
        this.service = service;
        this.store = store;
        this.verification = verification;
    }

    @PostMapping("/api/v1/wires")
    public ResponseEntity<Wire> create(@RequestBody(required = false) CreateWire in,
                                       @RequestHeader(name = IAP_EMAIL_HEADER, required = false) String iapUser) {
        String user = iapUser == null || iapUser.isBlank() ? "local-user"
                : iapUser.substring(iapUser.indexOf(':') + 1);
        WireService.Created c = service.create(in, user);
        return ResponseEntity.status(c.existing() ? HttpStatus.OK : HttpStatus.CREATED).body(c.wire());
    }

    @GetMapping("/api/v1/wires/{id}")
    public ResponseEntity<?> get(@PathVariable String id) {
        return store.get(id).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "not_found", "message", "Unknown transaction")));
    }

    @GetMapping("/api/v1/wires")
    public List<Wire> list(@RequestParam(required = false) String status,
                           @RequestParam(defaultValue = "50") int limit) {
        return store.list(status, Math.max(1, Math.min(limit, 200)));
    }

    /** Customer picker for the form (from App 2; SINs already masked there). */
    @GetMapping("/api/v1/customers")
    public List<Map<String, Object>> customers() {
        return verification.customers();
    }

    /** The 11 demonstration scenarios, to fill the form quickly. */
    @GetMapping("/api/v1/scenarios")
    public List<Map<String, Object>> scenarios() {
        return verification.scenarios();
    }

    @ExceptionHandler(InvalidWireException.class)
    ResponseEntity<Map<String, String>> invalid(InvalidWireException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "validation_error", "message", e.getMessage()));
    }

    @ExceptionHandler(TransactionIdConflictException.class)
    ResponseEntity<Map<String, String>> conflict(TransactionIdConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "transaction_id_conflict", "message", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "validation_error",
                "message", "body must be a JSON object with the expected field types"));
    }

    @ExceptionHandler(VerificationClient.Unavailable.class)
    ResponseEntity<Map<String, String>> appTwoDown(VerificationClient.Unavailable e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "verification_unavailable", "message", "The verification service is unreachable"));
    }

    /** MongoDB error before the save was confirmed. A resend with the same transaction id is always safe. */
    @ExceptionHandler(MongoException.class)
    ResponseEntity<Map<String, String>> dbDown(MongoException e) {
        log.atError().addKeyValue("error_category", "database").addKeyValue("error", e.toString())
                .log("wire_store_unavailable");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "temporarily_unavailable", "message", "The wire could not be confirmed. Please try again shortly with the same transaction ID."));
    }
}
