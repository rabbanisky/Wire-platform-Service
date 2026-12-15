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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API behind the App 1 UI (static/index.html). */
@RestController
public class WireController {

    private static final Logger log = LoggerFactory.getLogger(WireController.class);
    private final WireService service;
    private final WireStore store;
    private final VerificationClient verification;
    private final Actor.Resolver actors;

    public WireController(WireService service, WireStore store, VerificationClient verification, Actor.Resolver actors) {
        this.service = service;
        this.store = store;
        this.verification = verification;
        this.actors = actors;
    }

    @PostMapping("/api/v1/wires")
    public ResponseEntity<Wire> create(@RequestBody(required = false) CreateWire in, Authentication authentication) {
        // the submitter is the verified email address of the signed-in caller, never a header the client can set
        Actor actor = actors.of(authentication);
        WireService.Created c = service.create(in, actor.email());
        if (c.existing() && !actor.canSee(c.wire())) {
            // someone else's wire: do not hand it back, even for identical content
            throw new TransactionIdConflictException("Transaction ID " + c.wire().transactionId()
                    + " is already used by a different wire. Use a new ID to send this one.");
        }
        return ResponseEntity.status(c.existing() ? HttpStatus.OK : HttpStatus.CREATED).body(c.wire());
    }

    @GetMapping("/api/v1/wires/{id}")
    public ResponseEntity<?> get(@PathVariable String id, Authentication authentication) {
        Actor actor = actors.of(authentication);
        // a wire that belongs to someone else looks the same as one that does not exist
        return store.get(id).filter(actor::canSee).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "not_found", "message", "Unknown transaction")));
    }

    @GetMapping("/api/v1/wires")
    public List<Wire> list(@RequestParam(required = false) String status,
                           @RequestParam(defaultValue = "50") int limit, Authentication authentication) {
        Actor actor = actors.of(authentication);
        return store.list(status, actor.analyst() ? null : actor.email(), Math.max(1, Math.min(limit, 200)));
    }

    /** Customer picker for the form (from App 2; SINs already masked there). Only analysts see addresses and limits. */
    @GetMapping("/api/v1/customers")
    public List<Map<String, Object>> customers(Authentication authentication) {
        List<Map<String, Object>> all = verification.customers();
        if (actors.of(authentication).analyst()) {
            return all;
        }
        return all.stream().map(c -> {
            Map<String, Object> name = new java.util.LinkedHashMap<>();
            name.put("customer_id", c.get("customer_id"));
            name.put("name", c.get("name"));
            return name;
        }).toList();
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

    /** Signed in but not allowed: the security filter answers 403 itself; this covers the same case reached in a handler. */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Map<String, String>> denied(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "forbidden", "message", "This account is not allowed to use this service"));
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
