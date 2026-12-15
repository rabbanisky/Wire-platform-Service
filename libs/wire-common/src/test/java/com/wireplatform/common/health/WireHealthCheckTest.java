package com.wireplatform.common.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class WireHealthCheckTest {

    private boolean fail;

    private final WireHealthCheck check = new WireHealthCheck() {
        @Override
        public String component() {
            return "probe-component";
        }

        @Override
        protected Result check() {
            if (fail) {
                throw new IllegalStateException("no route to database");
            }
            return Result.up(Map.of());
        }
    };

    @Test
    void logsOnlyChangesAndGivesTheReason(CapturedOutput output) {
        assertThat(check.isUp()).isTrue();
        assertThat(output.getAll()).doesNotContain("probe-component");

        fail = true;
        assertThat(check.isUp()).isFalse();
        check.health();
        assertThat(output.getAll().split("health_down", -1)).hasSize(2); // once, not once per check
        assertThat(output.getAll()).contains("no route to database");

        fail = false;
        check.health();
        assertThat(output.getAll()).containsOnlyOnce("health_recovered");
    }
}
