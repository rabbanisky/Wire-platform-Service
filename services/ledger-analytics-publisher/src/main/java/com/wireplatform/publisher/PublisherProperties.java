package com.wireplatform.publisher;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * wire.publisher.*
 *
 * @param sink      "pubsub" in GCP, "log" locally (prints each event as one JSON log line)
 * @param leaseTtl  a lease not renewed for this long is taken over by the standby in the other region
 * @param maxLag    stream lag above this marks the streamLag health component DOWN (alert)
 */
@ConfigurationProperties("wire.publisher")
public record PublisherProperties(String sink, PubSub pubsub, String leaseName, Duration leaseTtl,
                                  Duration leaseRenew, Duration maxLag) {

    public record PubSub(String projectId, String topic, String emulatorHost) {
    }
}
