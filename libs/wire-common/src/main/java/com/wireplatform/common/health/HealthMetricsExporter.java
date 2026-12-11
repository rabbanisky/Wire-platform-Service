package com.wireplatform.common.health;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Publishes every {@link WireHealthCheck} as {@code wire_health_up{component="..."}} (1 = UP, 0 = DOWN),
 * refreshed every 15 s in the background so a metrics scrape never waits on a dependency.
 */
public class HealthMetricsExporter implements SmartInitializingSingleton, DisposableBean {

    private final List<WireHealthCheck> checks;
    private final MeterRegistry registry;
    private final long periodSeconds;
    private final Map<String, Double> last = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "health-metrics");
        t.setDaemon(true);
        return t;
    });

    public HealthMetricsExporter(List<WireHealthCheck> checks, MeterRegistry registry, long periodSeconds) {
        this.checks = checks;
        this.registry = registry;
        this.periodSeconds = periodSeconds;
    }

    @Override
    public void afterSingletonsInstantiated() {
        for (WireHealthCheck c : checks) {
            last.put(c.component(), 0.0);
            Gauge.builder("wire.health.up", last, m -> m.getOrDefault(c.component(), 0.0))
                    .description("1 when the health component is UP, 0 when DOWN")
                    .tag("component", c.component())
                    .register(registry);
        }
        scheduler.scheduleWithFixedDelay(this::refresh, 0, periodSeconds, TimeUnit.SECONDS);
    }

    void refresh() {
        for (WireHealthCheck c : checks) {
            last.put(c.component(), c.isUp() ? 1.0 : 0.0);
        }
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }
}
