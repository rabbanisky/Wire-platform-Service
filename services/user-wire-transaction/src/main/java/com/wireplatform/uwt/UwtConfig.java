package com.wireplatform.uwt;

import com.wireplatform.common.health.WireHealthCheck;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class UwtConfig {

    /** Reported only (not in readiness): with App 2 down, wires are still accepted and queued by the outbox. */
    @Bean(name = "verificationHealthIndicator")
    WireHealthCheck verificationHealthIndicator(VerificationClient client) {
        return new WireHealthCheck() {
            @Override
            public String component() {
                return "verification";
            }

            @Override
            protected Result check() {
                return new Result(!client.customers().isEmpty(), Map.of());
            }
        };
    }
}
