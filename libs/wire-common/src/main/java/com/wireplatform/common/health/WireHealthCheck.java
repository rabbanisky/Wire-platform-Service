package com.wireplatform.common.health;

import java.util.Map;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * A health check that is both an actuator {@link HealthIndicator} (bean name decides the component name,
 * e.g. bean "mongoHealthIndicator" shows as "mongo") and a metric ({@code wire_health_up{component}}).
 */
public abstract class WireHealthCheck implements HealthIndicator {

    /** Component label used in the {@code wire_health_up} metric. */
    public abstract String component();

    /** Runs the check. Return details to show; throw or return false-y result for DOWN. */
    protected abstract Result check() throws Exception;

    @Override
    public Health health() {
        try {
            Result r = check();
            return (r.up() ? Health.up() : Health.down()).withDetails(r.details()).build();
        } catch (Exception e) {
            return Health.down().withDetail("error", e.getClass().getSimpleName()).build();
        }
    }

    public boolean isUp() {
        try {
            return check().up();
        } catch (Exception e) {
            return false;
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
