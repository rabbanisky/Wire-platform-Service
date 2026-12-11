package com.wireplatform.uwt;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** wire.uwt.*: downstream verification service and outbox retry policy. */
@ConfigurationProperties("wire.uwt")
public record UwtProperties(String sharedSecret, Verification verification, Outbox outbox) {

    public record Verification(String url, Duration timeout) {
    }

    /**
     * @param maxAttempts  attempts before a wire becomes FAILED (an operator alert)
     * @param baseBackoff  wait after the first failed attempt; doubles each time
     * @param staleAfter   a wire left RECEIVED/SUBMITTED this long (pod died mid-call) is resubmitted
     * @param lockTtl      how long one pod holds the outbox lock
     */
    public record Outbox(int maxAttempts, Duration baseBackoff, Duration staleAfter, Duration lockTtl, int batchSize) {
    }
}
