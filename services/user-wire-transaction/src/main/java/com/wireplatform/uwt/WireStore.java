package com.wireplatform.uwt;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.lte;
import static com.mongodb.client.model.Filters.or;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import com.wireplatform.uwt.WireModels.Location;
import com.wireplatform.uwt.WireModels.Wire;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.Decimal128;
import org.springframework.stereotype.Component;

/**
 * MongoDB database user-wire-transaction. The wires collection doubles as the outbox: a wire that could not be
 * delivered stays PENDING_RETRY with next_attempt_at, and {@link OutboxRetrier} picks it up.
 */
@Component
public class WireStore {

    static final String WIRES = "wire_transactions";
    static final String LOCKS = "scheduler_locks";

    private final MongoCollection<Document> wires;
    private final MongoCollection<Document> locks;

    public WireStore(MongoDatabase db) {
        this.wires = db.getCollection(WIRES);
        this.locks = db.getCollection(LOCKS);
    }

    public void createIndexes() {
        wires.createIndex(Indexes.compoundIndex(Indexes.ascending("status"), Indexes.ascending("next_attempt_at")),
                new IndexOptions().name("status_next_attempt"));
        wires.createIndex(Indexes.descending("created_at"), new IndexOptions().name("created_at_desc"));
        wires.createIndex(Indexes.ascending("customer_id"), new IndexOptions().name("customer_id"));
    }

    /** Inserts a new wire as RECEIVED; returns empty if that transaction id already exists. */
    public Optional<Wire> insertReceived(Wire w) {
        try {
            wires.insertOne(toDoc(w));
            return Optional.of(w);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) {
                return Optional.empty();
            }
            throw e;
        }
    }

    public Optional<Wire> get(String id) {
        return Optional.ofNullable(wires.find(eq("_id", id)).first()).map(WireStore::fromDoc);
    }

    public List<Wire> list(String status, int limit) {
        Bson filter = status == null || status.isBlank() ? new Document() : eq("status", status);
        List<Wire> out = new ArrayList<>();
        wires.find(filter).sort(Sorts.descending("created_at")).limit(limit).forEach(d -> out.add(fromDoc(d)));
        return out;
    }

    /** Claims a wire for a delivery attempt: status SUBMITTED, attempts + 1. Empty if it is already terminal. */
    public Optional<Wire> claimForSubmit(String id, Instant now) {
        Document d = wires.findOneAndUpdate(
                and(eq("_id", id), in("status", WireModels.RECEIVED, WireModels.SUBMITTED, WireModels.PENDING_RETRY)),
                Updates.combine(Updates.set("status", WireModels.SUBMITTED), Updates.inc("attempts", 1),
                        Updates.set("updated_at", Date.from(now))),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(d).map(WireStore::fromDoc);
    }

    public Wire finish(String id, String status, Map<String, Object> verification, Map<String, Object> clearance,
                       String lastError, Instant now) {
        List<Bson> sets = new ArrayList<>(List.of(Updates.set("status", status), Updates.set("updated_at", Date.from(now)),
                Updates.unset("next_attempt_at"), Updates.set("last_error", lastError)));
        if (verification != null) {
            sets.add(Updates.set("verification", new Document(verification)));
        }
        if (clearance != null) {
            sets.add(Updates.set("clearance", new Document(clearance)));
        }
        Document d = wires.findOneAndUpdate(eq("_id", id), Updates.combine(sets),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return fromDoc(d);
    }

    public Wire scheduleRetry(String id, Instant nextAttempt, String lastError, Instant now) {
        Document d = wires.findOneAndUpdate(eq("_id", id), Updates.combine(Updates.set("status", WireModels.PENDING_RETRY),
                        Updates.set("next_attempt_at", Date.from(nextAttempt)), Updates.set("last_error", lastError),
                        Updates.set("updated_at", Date.from(now))),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return fromDoc(d);
    }

    /** Wires due for (re)delivery: PENDING_RETRY whose time has come, or stuck RECEIVED/SUBMITTED. */
    public List<String> due(Instant now, Instant staleBefore, int limit) {
        List<String> ids = new ArrayList<>();
        wires.find(or(and(eq("status", WireModels.PENDING_RETRY), lte("next_attempt_at", Date.from(now))),
                        and(in("status", WireModels.RECEIVED, WireModels.SUBMITTED), lt("updated_at", Date.from(staleBefore)))))
                .sort(Sorts.ascending("updated_at")).limit(limit).forEach(d -> ids.add(d.getString("_id")));
        return ids;
    }

    public long countByStatus(String status) {
        return wires.countDocuments(eq("status", status));
    }

    /** One pod at a time runs the outbox, across both regions (shared database). */
    public boolean tryLock(String name, String owner, Instant now, Instant until) {
        try {
            Document d = locks.findOneAndUpdate(and(eq("_id", name), or(lt("locked_until", Date.from(now)), eq("owner", owner))),
                    Updates.combine(Updates.set("owner", owner), Updates.set("locked_until", Date.from(until))),
                    new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
            return d != null && owner.equals(d.getString("owner"));
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) {
                return false; // someone else holds an unexpired lock
            }
            throw e;
        }
    }

    static Document toDoc(Wire w) {
        Document d = new Document("_id", w.transactionId()).append("transaction_id", w.transactionId())
                .append("customer_id", w.customerId()).append("trans_amount", new Decimal128(w.transAmount()))
                .append("currency", w.currency())
                .append("location", new Document("city", w.location().city()).append("country", w.location().country()))
                .append("timestamp", w.timestamp()).append("status", w.status()).append("submitted_by", w.submittedBy())
                .append("attempts", w.attempts()).append("created_at", Date.from(w.createdAt()))
                .append("updated_at", Date.from(w.updatedAt())).append("region", w.region());
        return d;
    }

    @SuppressWarnings("unchecked")
    static Wire fromDoc(Document d) {
        Document loc = d.get("location", Document.class);
        Object amt = d.get("trans_amount");
        BigDecimal amount = amt instanceof Decimal128 dec ? dec.bigDecimalValue() : new BigDecimal(String.valueOf(amt));
        Date next = d.getDate("next_attempt_at");
        return new Wire(d.getString("_id"), d.getString("customer_id"), amount, d.getString("currency"),
                new Location(loc.getString("city"), loc.getString("country")), d.getString("timestamp"),
                d.getString("status"), d.getString("submitted_by"), d.getInteger("attempts", 0),
                d.getDate("created_at").toInstant(), d.getDate("updated_at").toInstant(),
                next == null ? null : next.toInstant(), d.getString("last_error"),
                plain(d.get("verification", Document.class)), plain(d.get("clearance", Document.class)),
                d.getString("region"));
    }

    /** BSON document -> plain map for JSON output (Decimal128 -> BigDecimal, dates -> Instant). */
    static Map<String, Object> plain(Document d) {
        if (d == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        d.forEach((k, v) -> out.put(k, plainValue(v)));
        return out;
    }

    private static Object plainValue(Object v) {
        if (v instanceof Document doc) {
            return plain(doc);
        }
        if (v instanceof List<?> list) {
            return list.stream().map(WireStore::plainValue).toList();
        }
        if (v instanceof Decimal128 dec) {
            return dec.bigDecimalValue();
        }
        if (v instanceof Date date) {
            return date.toInstant();
        }
        return v;
    }
}
