package com.wireplatform.publisher;

import com.wireplatform.common.health.WireHealthCheck;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class PublisherHealth {

    /**
     * streamLag: DOWN when the leader is behind by more than max-lag or has made no progress for that long.
     * A standby (not leader) is healthy by design.
     */
    @Bean(name = "streamLagHealthIndicator")
    WireHealthCheck streamLagHealthIndicator(LedgerStreamer streamer, PublisherProperties props) {
        return new WireHealthCheck() {
            @Override
            public String component() {
                return "streamLag";
            }

            @Override
            protected Result check() {
                if (!streamer.isLeader()) {
                    return Result.up(Map.of("role", "standby"));
                }
                long max = props.maxLag().toMillis();
                boolean ok = streamer.lag().toMillis() <= max && streamer.millisSinceProgress() <= max;
                return new Result(ok, Map.of("role", "leader", "streaming", streamer.isStreaming(),
                        "lag_seconds", streamer.lag().toSeconds()));
            }
        };
    }

    /**
     * publish: DOWN while the leader's latest publish failed. Deliberately not part of readiness, so that a Pub/Sub
     * outage alerts without blocking a rollout.
     */
    @Bean(name = "publishHealthIndicator")
    WireHealthCheck publishHealthIndicator(LedgerStreamer streamer) {
        return new WireHealthCheck() {
            @Override
            public String component() {
                return "publish";
            }

            @Override
            protected Result check() {
                return new Result(!streamer.lastPublishFailed(), Map.of("leader", streamer.isLeader()));
            }
        };
    }

    @Bean(name = "sinkHealthIndicator")
    WireHealthCheck sinkHealthIndicator(LedgerSink sink, PublisherProperties props) {
        return new WireHealthCheck() {
            @Override
            public String component() {
                return "sink";
            }

            @Override
            protected Result check() {
                return new Result(sink.healthy(), Map.of("type", props.sink()));
            }
        };
    }
}
