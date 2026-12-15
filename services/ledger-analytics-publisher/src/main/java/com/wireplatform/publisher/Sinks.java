package com.wireplatform.publisher;

import com.google.api.core.ApiFuture;
import com.google.api.gax.core.NoCredentialsProvider;
import com.google.api.gax.grpc.GrpcTransportChannel;
import com.google.api.gax.rpc.FixedTransportChannelProvider;
import com.google.cloud.pubsub.v1.Publisher;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.TopicName;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class Sinks {

    private static final Logger log = LoggerFactory.getLogger(Sinks.class);

    @Bean(destroyMethod = "close")
    LedgerSink ledgerSink(PublisherProperties props) throws Exception {
        if ("pubsub".equalsIgnoreCase(props.sink())) {
            return new PubSubSink(props.pubsub());
        }
        log.atInfo().addKeyValue("sink", "log").log("ledger_sink");
        return new LogSink();
    }

    /** Local development: one JSON log line per ledger event. */
    static final class LogSink implements LedgerSink {
        private static final Logger events = LoggerFactory.getLogger("ledger-events");

        @Override
        public void publish(String json, String orderingKey) {
            events.info("ledger_event key={} payload={}", orderingKey, json);
        }
    }

    /**
     * Pub/Sub publisher with message ordering per customer. Credentials come from Workload Identity in GKE
     * (Application Default Credentials); set emulator-host to use the local Pub/Sub emulator.
     */
    static final class PubSubSink implements LedgerSink {
        private final Publisher publisher;
        private final ManagedChannel channel;

        PubSubSink(PublisherProperties.PubSub cfg) throws Exception {
            if (cfg == null || cfg.projectId() == null || cfg.projectId().isBlank() || cfg.topic() == null || cfg.topic().isBlank()) {
                throw new IllegalStateException("wire.publisher.pubsub.project-id and .topic are required when sink=pubsub");
            }
            Publisher.Builder b = Publisher.newBuilder(TopicName.of(cfg.projectId(), cfg.topic()))
                    .setEnableMessageOrdering(true);
            if (cfg.emulatorHost() != null && !cfg.emulatorHost().isBlank()) {
                channel = ManagedChannelBuilder.forTarget(cfg.emulatorHost()).usePlaintext().build();
                b.setChannelProvider(FixedTransportChannelProvider.create(GrpcTransportChannel.create(channel)))
                        .setCredentialsProvider(NoCredentialsProvider.create());
            } else {
                channel = null;
            }
            publisher = b.build();
            log.atInfo().addKeyValue("sink", "pubsub")
                    .addKeyValue("topic", "projects/" + cfg.projectId() + "/topics/" + cfg.topic()).log("ledger_sink");
        }

        @Override
        public void publish(String json, String orderingKey) throws Exception {
            PubsubMessage msg = PubsubMessage.newBuilder()
                    .setData(ByteString.copyFrom(json, StandardCharsets.UTF_8))
                    .setOrderingKey(orderingKey)
                    .build();
            ApiFuture<String> f = publisher.publish(msg);
            try {
                f.get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                publisher.resumePublish(orderingKey); // ordering keys pause after a failure
                throw e;
            }
        }

        @Override
        public void close() {
            try {
                publisher.shutdown();
                publisher.awaitTermination(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (channel != null) {
                channel.shutdownNow();
            }
        }
    }
}
