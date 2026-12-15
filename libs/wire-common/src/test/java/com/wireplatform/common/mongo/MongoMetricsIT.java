package com.wireplatform.common.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
class MongoMetricsIT {

    @Test
    void commandsAndPoolAreMeasuredWithoutAPerStartTag() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MongoClientSettings.Builder settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(System.getenv("MONGO_TEST_URI")));
        MongoMetrics.register(settings, registry);

        try (MongoClient client = MongoClients.create(settings.build())) {
            MongoDatabase db = client.getDatabase("mongo-metrics-it");
            db.getCollection("things").insertOne(new Document("_id", 1));
            db.drop();

            assertThat(registry.get("mongodb.driver.commands").tag("command", "insert").tag("collection", "things")
                    .tag("status", "SUCCESS").timer().count()).isEqualTo(1);
            assertThat(registry.get("mongodb.driver.pool.size").gauges()).isNotEmpty();
            assertThat(registry.getMeters()).extracting(Meter::getId)
                    .allSatisfy(id -> assertThat(id.getTag("cluster.id")).isNull());
        }
    }
}
