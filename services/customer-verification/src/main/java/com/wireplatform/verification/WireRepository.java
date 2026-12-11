package com.wireplatform.verification;

import static com.mongodb.client.model.Filters.eq;

import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.Sorts;
import com.wireplatform.verification.Models.Customer;
import com.wireplatform.verification.Models.DataUnavailableException;
import com.wireplatform.verification.Models.Location;
import com.wireplatform.verification.Models.SimulatedTxn;
import com.wireplatform.verification.Models.Txn;
import com.wireplatform.verification.Models.Verdict;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.stereotype.Component;

/**
 * MongoDB database wire-verification: customers, simulated_transactions, verifications.
 * Every call reads the database, so a profile change applies at once. Driver errors become
 * {@link DataUnavailableException} (fail closed: no decision without the customer profile).
 */
@Component
public class WireRepository {

    static final String CUSTOMERS = "customers";
    static final String SIMULATED = "simulated_transactions";
    static final String VERIFICATIONS = "verifications";

    private final MongoCollection<Document> customers;
    private final MongoCollection<Document> simulated;
    private final MongoCollection<Document> verifications;

    public WireRepository(MongoDatabase db) {
        this.customers = db.getCollection(CUSTOMERS);
        this.simulated = db.getCollection(SIMULATED);
        this.verifications = db.getCollection(VERIFICATIONS);
    }

    public void createIndexes() {
        customers.createIndex(Indexes.ascending("customer_id"), new IndexOptions().unique(true).name("customer_id_unique"));
        simulated.createIndex(Indexes.ascending("transaction_id"), new IndexOptions().unique(true).name("transaction_id_unique"));
        verifications.createIndex(Indexes.descending("verified_at"), new IndexOptions().name("verified_at_desc"));
    }

    private static <T> T guard(Supplier<T> op) {
        try {
            return op.get();
        } catch (MongoException e) {
            throw new DataUnavailableException("customer data store unavailable: " + e.getClass().getSimpleName(), e);
        }
    }

    public Customer customer(String customerId) {
        return guard(() -> {
            Document d = customers.find(eq("customer_id", customerId)).first();
            return d == null ? null : toCustomer(d);
        });
    }

    public long customerCount() {
        return guard(customers::estimatedDocumentCount);
    }

    public List<Customer> customers() {
        return guard(() -> {
            List<Customer> out = new ArrayList<>();
            customers.find().sort(Sorts.ascending("customer_id")).forEach(d -> out.add(toCustomer(d)));
            return out;
        });
    }

    public List<SimulatedTxn> simulated() {
        return guard(() -> {
            List<SimulatedTxn> out = new ArrayList<>();
            simulated.find().sort(Sorts.ascending("transaction_id")).forEach(d -> {
                Document loc = d.get("location", Document.class);
                out.add(new SimulatedTxn(d.getString("transaction_id"), d.getString("customer_id"),
                        dec(d.get("trans_amount")), d.getString("currency"),
                        new Location(loc.getString("city"), loc.getString("country")),
                        d.getString("timestamp"), d.getString("scenario")));
            });
            return out;
        });
    }

    /** Upsert by customer_id (seed and admin import). */
    public void upsertCustomer(Customer c) {
        guard(() -> customers.replaceOne(eq("customer_id", c.customerId()), fromCustomer(c),
                new ReplaceOptions().upsert(true)));
    }

    public void upsertSimulated(SimulatedTxn t) {
        Document d = new Document("transaction_id", t.transactionId()).append("customer_id", t.customerId())
                .append("trans_amount", new Decimal128(t.transAmount())).append("currency", t.currency())
                .append("location", new Document("city", t.location().city()).append("country", t.location().country()))
                .append("timestamp", t.timestamp()).append("scenario", t.scenario());
        guard(() -> simulated.replaceOne(eq("transaction_id", t.transactionId()), d, new ReplaceOptions().upsert(true)));
    }

    /** Audit record of each decision, keyed by transaction id (a retry overwrites with the same decision). */
    public void saveVerification(Txn txn, Verdict v, Instant at) {
        List<Document> reasons = v.reasons().stream()
                .map(r -> new Document("code", r.code()).append("message", r.message()).append("points", r.points()))
                .toList();
        Document d = new Document("_id", txn.transactionId()).append("transaction_id", txn.transactionId())
                .append("customer_id", txn.customerId()).append("amount", new Decimal128(txn.transAmount()))
                .append("currency", txn.currency()).append("country", txn.location().country())
                .append("decision", v.decision()).append("risk_score", v.riskScore()).append("reasons", reasons)
                .append("verified_at", Date.from(at));
        guard(() -> verifications.replaceOne(eq("_id", txn.transactionId()), d, new ReplaceOptions().upsert(true)));
    }

    static Customer toCustomer(Document d) {
        return new Customer(d.getString("customer_id"), d.getString("name"), d.getString("address"),
                d.getString("sin"), d.getString("home_city"), d.getString("home_country"), dec(d.get("wire_limit")));
    }

    static Document fromCustomer(Customer c) {
        return new Document("customer_id", c.customerId()).append("name", c.name()).append("address", c.address())
                .append("sin", c.sin()).append("home_city", c.homeCity()).append("home_country", c.homeCountry())
                .append("wire_limit", new Decimal128(c.wireLimit()));
    }

    static BigDecimal dec(Object o) {
        if (o instanceof Decimal128 d) {
            return d.bigDecimalValue();
        }
        return o == null ? null : new BigDecimal(String.valueOf(o));
    }
}
