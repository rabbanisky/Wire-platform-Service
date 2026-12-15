package com.wireplatform.common.mongo;

import com.mongodb.MongoClientSettings;
import com.mongodb.event.CommandEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.binder.mongodb.DefaultMongoCommandTagsProvider;
import io.micrometer.core.instrument.binder.mongodb.DefaultMongoConnectionPoolTagsProvider;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsCommandListener;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsConnectionPoolListener;
import java.util.stream.StreamSupport;

/**
 * Driver metrics: {@code mongodb_driver_commands_seconds} (command, collection, server, status) and the
 * {@code mongodb_driver_pool_*} gauges. Micrometer's {@code cluster.id} tag is dropped: it is new on every start, so
 * each restart would create a new set of series.
 */
public final class MongoMetrics {

    private MongoMetrics() {
    }

    public static void register(MongoClientSettings.Builder settings, MeterRegistry registry) {
        DefaultMongoConnectionPoolTagsProvider pool = new DefaultMongoConnectionPoolTagsProvider();
        settings.addCommandListener(new MongoMetricsCommandListener(registry, new CommandTags()));
        settings.applyToConnectionPoolSettings(b -> b.addConnectionPoolListener(new MongoMetricsConnectionPoolListener(
                registry, event -> withoutClusterId(pool.connectionPoolTags(event)))));
    }

    private static final class CommandTags extends DefaultMongoCommandTagsProvider {
        @Override
        public Iterable<Tag> commandTags(CommandEvent event) {
            return withoutClusterId(super.commandTags(event));
        }
    }

    private static Iterable<Tag> withoutClusterId(Iterable<Tag> tags) {
        return StreamSupport.stream(tags.spliterator(), false).filter(t -> !t.getKey().equals("cluster.id")).toList();
    }
}
