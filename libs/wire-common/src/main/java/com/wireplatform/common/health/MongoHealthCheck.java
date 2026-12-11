package com.wireplatform.common.health;

import com.mongodb.client.MongoDatabase;
import java.util.Map;
import org.bson.Document;

/** Pings the service's own MongoDB database (readiness). */
public class MongoHealthCheck extends WireHealthCheck {

    private final MongoDatabase database;

    public MongoHealthCheck(MongoDatabase database) {
        this.database = database;
    }

    @Override
    public String component() {
        return "mongo";
    }

    @Override
    protected Result check() {
        Document r = database.runCommand(new Document("ping", 1));
        boolean ok = r.get("ok") instanceof Number n && n.doubleValue() == 1.0;
        return new Result(ok, Map.of("database", database.getName()));
    }
}
