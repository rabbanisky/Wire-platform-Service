package com.wireplatform.publisher;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The standby asks for a lease someone else holds: the answer is "no", not an error. */
@EnabledIfEnvironmentVariable(named = "MONGO_TEST_URI", matches = ".+")
class LeaderLeaseIT {

    @Test
    void standbyIsToldTheLeaseIsTaken() {
        try (MongoClient client = MongoClients.create(System.getenv("MONGO_TEST_URI"))) {
            MongoDatabase db = client.getDatabase("lease-it");
            db.drop();
            Instant now = Instant.now();
            LeaderLease leader = new LeaderLease(db, "l", "pod-a", "central");
            LeaderLease standby = new LeaderLease(db, "l", "pod-b", "east");

            assertThat(leader.acquireOrRenew(now, now.plusSeconds(30))).isTrue();
            assertThat(standby.acquireOrRenew(now, now.plusSeconds(30))).isFalse();
            assertThat(leader.acquireOrRenew(now, now.plusSeconds(30))).isTrue();

            leader.release();
            assertThat(standby.acquireOrRenew(now, now.plusSeconds(30))).isTrue();
            db.drop();
        }
    }
}
