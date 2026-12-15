package com.wireplatform.common.health;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * A health check that is both an actuator {@link HealthIndicator} (bean name decides the component name,
 * e.g. bean "mongoHealthIndicator" shows as "mongo") and a metric ({@code wire_health_up{component}}).
 */
public abstract class WireHealthCheck implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(WireHealthCheck.class);

    /** Last result seen; starts UP so that a check which is DOWN from the start is reported. */
    private final AtomicBoolean lastUp = new AtomicBoolean(true);

    /** Component label used in the {@code wire_health_up} metric. */
    public abstract String component();

    /** Runs the check. Return details to show; throw or return false-y result for DOWN. */
    protected abstract Result check() throws Exception;

    @Override
    public Health health() {
        try {
            Result r = evaluate();
            return (r.up() ? Health.up() : Health.down()).withDetails(r.details()).build();
        } catch (Exception e) {
            return Health.down().withDetail("error", e.getClass().getSimpleName()).build();
        }
    }

    public boolean isUp() {
        try {
            return evaluate().up();
        } catch (Exception e) {
            return false;
        }
    }

    /** Runs the check and logs a change between UP and DOWN, with the reason the check gave. */
    private Result evaluate() throws Exception {
        try {
            Result r = check();
            if (lastUp.getAndSet(r.up()) != r.up()) {
                if (r.up()) {
                    log.atInfo().addKeyValue("component", component()).log("health_recovered");
                } else {
                    log.atWarn().addKeyValue("error_category", "health").addKeyValue("component", component())
                            .addKeyValue("details", r.details()).log("health_down");
                }
            }
            return r;
        } catch (Exception e) {
            if (lastUp.getAndSet(false)) {
                log.atWarn().addKeyValue("error_category", "health").addKeyValue("component", component())
                        .addKeyValue("error_type", e.getClass().getName()).addKeyValue("error", e.getMessage())
                        .log("health_down");
            }
            throw e;
        }
    }

    public record Result(boolean up, Map<String, Object> details) {
        public static Result up(Map<String, Object> details) {
            return new Result(true, details);
        }

        public static Result down(Map<String, Object> details) {
            return new Result(false, details);
        }
    }
}
