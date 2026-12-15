package com.wireplatform.verification;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoDatabase;
import java.util.Date;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Creates indexes and applies each seed change once per database, recorded in seed_changelog. Upserts are
 * idempotent, so pods starting at the same time cannot duplicate data. Disable with wire.seed.enabled=false.
 */
@Component
class SeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedRunner.class);

    private final WireRepository repo;
    private final MongoDatabase db;
    private final boolean enabled;

    SeedRunner(WireRepository repo, MongoDatabase db, @Value("${wire.seed.enabled:true}") boolean enabled) {
        this.repo = repo;
        this.db = db;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            repo.createIndexes();
            if (!enabled) {
                return;
            }
            var changelog = db.getCollection("seed_changelog");
            if (changelog.find(new Document("_id", SeedData.CHANGE_ID)).first() != null) {
                return;
            }
            SeedData.CUSTOMERS.forEach(repo::upsertCustomer);
            SeedData.SCENARIOS.forEach(repo::upsertSimulated);
            try {
                changelog.insertOne(new Document("_id", SeedData.CHANGE_ID).append("applied_at", new Date())
                        .append("customers", SeedData.CUSTOMERS.size()).append("scenarios", SeedData.SCENARIOS.size()));
            } catch (MongoWriteException e) {
                if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                    throw e;
                }
            }
            log.atInfo().addKeyValue("change", SeedData.CHANGE_ID).addKeyValue("customers", SeedData.CUSTOMERS.size())
                    .addKeyValue("scenarios", SeedData.SCENARIOS.size()).log("seed_applied");
        } catch (MongoException | Models.DataUnavailableException e) {
            // readiness stays DOWN (no customers) until MongoDB is reachable; the next restart retries the seed
            log.atError().addKeyValue("error_category", "database").setCause(e).log("seed_failed");
        }
    }
}
