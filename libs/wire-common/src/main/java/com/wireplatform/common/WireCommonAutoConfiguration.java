package com.wireplatform.common;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.ReadConcern;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.wireplatform.common.health.HealthMetricsExporter;
import com.wireplatform.common.health.MongoHealthCheck;
import com.wireplatform.common.health.WireHealthCheck;
import com.wireplatform.common.mongo.MongoMetrics;
import com.wireplatform.common.mongo.WireMongoProperties;
import com.wireplatform.common.web.CorrelationClientInterceptor;
import com.wireplatform.common.web.CorrelationFilter;
import com.wireplatform.common.web.SecurityHeadersFilter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/** Beans every wire service gets: MongoDB client + health, request correlation, health-as-metrics. */
@AutoConfiguration
@EnableConfigurationProperties(WireMongoProperties.class)
public class WireCommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "wire.mongo", name = "database")
    MongoClient mongoClient(WireMongoProperties props, @Value("${spring.application.name:wire}") String appName,
                            ObjectProvider<MeterRegistry> meters) {
        MongoClientSettings.Builder settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(props.connectionString()))
                .applicationName(appName)
                .writeConcern(WriteConcern.MAJORITY.withWTimeout(5, TimeUnit.SECONDS))
                .readConcern(ReadConcern.MAJORITY)
                .retryWrites(true)
                .retryReads(true)
                .applyToClusterSettings(b -> b.serverSelectionTimeout(props.timeout(), TimeUnit.MILLISECONDS))
                .applyToSocketSettings(b -> b.connectTimeout(props.timeout(), TimeUnit.MILLISECONDS)
                        .readTimeout(10, TimeUnit.SECONDS));
        meters.ifAvailable(registry -> MongoMetrics.register(settings, registry));
        return MongoClients.create(settings.build());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "wire.mongo", name = "database")
    MongoDatabase mongoDatabase(MongoClient client, WireMongoProperties props) {
        return client.getDatabase(props.database());
    }

    /** Bean name "mongoHealthIndicator" -> actuator component "mongo" (used by the readiness group). */
    @Bean(name = "mongoHealthIndicator")
    @ConditionalOnProperty(prefix = "wire.mongo", name = "database")
    MongoHealthCheck mongoHealthIndicator(MongoDatabase database) {
        return new MongoHealthCheck(database);
    }

    @Bean
    HealthMetricsExporter healthMetricsExporter(List<WireHealthCheck> checks, MeterRegistry registry,
                                                @Value("${wire.health.metrics-period-seconds:15}") long period) {
        return new HealthMetricsExporter(checks, registry, period);
    }

    @Bean
    FilterRegistrationBean<CorrelationFilter> correlationFilter() {
        FilterRegistrationBean<CorrelationFilter> reg = new FilterRegistrationBean<>(new CorrelationFilter());
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return reg;
    }

    @Bean
    FilterRegistrationBean<SecurityHeadersFilter> securityHeadersFilter(@Value("${wire.security.csp:}") String csp) {
        FilterRegistrationBean<SecurityHeadersFilter> reg = new FilterRegistrationBean<>(new SecurityHeadersFilter(csp));
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return reg;
    }

    @Bean
    RestClientCustomizer correlationRestClientCustomizer() {
        return builder -> builder.requestInterceptor(new CorrelationClientInterceptor());
    }
}
