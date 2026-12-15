package com.wireplatform.clearance;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gte;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.wireplatform.clearance.ClearanceModels.Check;
import com.wireplatform.clearance.ClearanceModels.LedgerRecord;
import com.wireplatform.clearance.ClearanceModels.TransactionIn;
import com.wireplatform.clearance.ClearanceModels.VerificationIn;
import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Ledger in MongoDB database wire-clearance (replaces the Python Redis store).
 *
 * <p>Idempotency check, 24h velocity read, decision and ledger insert run in ONE multi-document
 * transaction that also bumps the customer's {@code customer_velocity} document. Two concurrent wires
 * for the same customer therefore hit a write conflict; the driver retries the loser, which then sees
 * the winner's settlement. This closes the race the Python README lists under "Limits".
 */
@Component
public class LedgerStore {

    static final String LEDGER = "ledger";
    static final String VELOCITY = "customer_velocity";
    private static final DateTimeFormatter STL_DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final MongoClient client;
    private final MongoCollection<Document> ledger;
    private final MongoCollection<Document> velocity;
    private final ClearanceProperties props;
    private final ClearanceDecider decider;
    private final Clock clock;
    private final String region;

    public LedgerStore(MongoClient client, MongoDatabase db, ClearanceProperties props, Clock clock,
                       @Value("${wire.region:local}") String region) {
        this.client = client;
        this.ledger = db.getCollection(LEDGER);
        this.velocity = db.getCollection(VELOCITY);
        this.props = props;
        this.decider = new ClearanceDecider(props);
        this.clock = clock;
        this.region = region;
    }

    @PostConstruct
    void createIndexes() {
        try {
            ledger.createIndex(Indexes.compoundIndex(Indexes.ascending("customer_id"), Indexes.ascending("status"),
                    Indexes.descending("processed_at")), new IndexOptions().name("customer_status_time"));
            ledger.createIndex(Indexes.descending("processed_at"), new IndexOptions().name("processed_at_desc"));
        } catch (RuntimeException e) {
            // the database may be down at start; readiness keeps the pod out of the load balancer until it is back
            org.slf4j.LoggerFactory.getLogger(LedgerStore.class).atWarn().addKeyValue("error_category", "database")
                    .addKeyValue("error", e.toString()).log("index_creation_deferred");
        }
    }

    public record Outcome(LedgerRecord record, boolean replayed) {
    }

    public Outcome process(TransactionIn txn, VerificationIn ver) {
        String id = txn.transactionId();
        String cid = txn.customerId();
        ensureVelocityDoc(cid);
        TransactionOptions opts = TransactionOptions.builder()
                .readConcern(ReadConcern.SNAPSHOT).writeConcern(WriteConcern.MAJORITY).build();
        try (ClientSession session = client.startSession()) {
            return session.withTransaction(() -> {
                Document existing = ledger.find(session, eq("_id", id)).first();
                if (existing != null) {
                    return new Outcome(fromDoc(existing), true);
                }
                Instant now = clock.instant();
                // touching the per-customer document serialises concurrent wires for this customer
                velocity.updateOne(session, eq("_id", cid),
                        Updates.combine(Updates.inc("version", 1L), Updates.set("updated_at", Date.from(now))));
                List<BigDecimal> recent = new ArrayList<>();
                ledger.find(session, and(eq("customer_id", cid), eq("status", ClearanceDecider.SETTLED),
                                gte("processed_at", Date.from(now.minusSeconds(props.windowSeconds())))))
                        .forEach(d -> recent.add(amount(d)));
                ClearanceDecider.Decision d = decider.decide(txn, ver, recent);
                LedgerRecord rec = new LedgerRecord(id, cid, txn.transAmount(),
                        txn.currency() == null ? "CAD" : txn.currency(), d.status(), d.rejectionCode(),
                        d.rejectionCode() == null ? settlementId(now) : null, d.checks(), now, region);
                ledger.insertOne(session, toDoc(rec));
                return new Outcome(rec, false);
            }, opts);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) {
                // another pod settled the same transaction a moment ago -> return its result
                return new Outcome(get(id).orElseThrow(() -> e), true);
            }
            throw e;
        }
    }

    private void ensureVelocityDoc(String cid) {
        try {
            velocity.updateOne(eq("_id", cid), Updates.setOnInsert("version", 0L), new UpdateOptions().upsert(true));
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
        }
    }

    public Optional<LedgerRecord> get(String transactionId) {
        return Optional.ofNullable(ledger.find(eq("_id", transactionId)).first()).map(LedgerStore::fromDoc);
    }

    public List<LedgerRecord> latest(int limit) {
        List<LedgerRecord> out = new ArrayList<>();
        ledger.find().sort(Sorts.descending("processed_at")).limit(limit).forEach(d -> out.add(fromDoc(d)));
        return out;
    }

    private static String settlementId(Instant now) {
        byte[] b = new byte[4];
        ThreadLocalRandom.current().nextBytes(b);
        return "STL-" + STL_DATE.format(now) + "-" + HexFormat.of().withUpperCase().formatHex(b);
    }

    static Document toDoc(LedgerRecord r) {
        List<Document> checks = r.checks().stream()
                .map(c -> new Document("check", c.check()).append("passed", c.passed()).append("detail", c.detail()))
                .toList();
        return new Document("_id", r.transactionId())
                .append("transaction_id", r.transactionId())
                .append("customer_id", r.customerId())
                .append("amount", new Decimal128(r.amount()))
                .append("currency", r.currency())
                .append("status", r.status())
                .append("rejection_code", r.rejectionCode())
                .append("settlement_id", r.settlementId())
                .append("checks", checks)
                .append("processed_at", Date.from(r.processedAt()))
                .append("region", r.region());
    }

    static LedgerRecord fromDoc(Document d) {
        List<Check> checks = new ArrayList<>();
        for (Document c : d.getList("checks", Document.class, List.of())) {
            checks.add(new Check(c.getString("check"), Boolean.TRUE.equals(c.getBoolean("passed")), c.getString("detail")));
        }
        return new LedgerRecord(d.getString("transaction_id"), d.getString("customer_id"), amount(d),
                d.getString("currency"), d.getString("status"), d.getString("rejection_code"),
                d.getString("settlement_id"), checks, d.getDate("processed_at").toInstant(), d.getString("region"));
    }

    private static BigDecimal amount(Document d) {
        Object a = d.get("amount");
        if (a instanceof Decimal128 dec) {
            return dec.bigDecimalValue();
        }
        return new BigDecimal(String.valueOf(a));
    }
}
