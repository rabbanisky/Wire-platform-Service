package com.wireplatform.publisher;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.or;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.util.Date;
import org.bson.Document;

/**
 * A lease document in wire-clearance.leader_lease. Exactly one publisher pod across both regions holds it; the
 * holder renews it every few seconds and the standby takes over once it has expired.
 */
public class LeaderLease {

    private final MongoCollection<Document> leases;
    private final String name;
    private final String holder;
    private final String region;

    public LeaderLease(MongoDatabase db, String name, String holder, String region) {
        this.leases = db.getCollection("leader_lease");
        this.name = name;
        this.holder = holder;
        this.region = region;
    }

    public String holder() {
        return holder;
    }

    /** Acquire a free/expired lease or renew our own. */
    public boolean acquireOrRenew(Instant now, Instant expiresAt) {
        try {
            Document d = leases.findOneAndUpdate(
                    and(eq("_id", name), or(lt("expires_at", Date.from(now)), eq("holder", holder))),
                    Updates.combine(Updates.set("holder", holder), Updates.set("region", region),
                            Updates.set("expires_at", Date.from(expiresAt)), Updates.set("renewed_at", Date.from(now))),
                    new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
            return d != null && holder.equals(d.getString("holder"));
        } catch (MongoException e) {
            // someone else holds it: findAndModify reports the clash as a command error, not a MongoWriteException
            if (ErrorCategory.fromErrorCode(e.getCode()) == ErrorCategory.DUPLICATE_KEY) {
                return false;
            }
            throw e;
        }
    }

    public void release() {
        leases.updateOne(and(eq("_id", name), eq("holder", holder)), Updates.set("expires_at", new Date(0)));
    }
}
