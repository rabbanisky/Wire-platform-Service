package com.wireplatform.verification;

import com.wireplatform.common.health.WireHealthCheck;
import com.wireplatform.common.security.HmacAuthFilter;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class VerificationConfig {

    /** user-wire-transaction calls /internal/** with an HMAC signature. */
    @Bean
    FilterRegistrationBean<HmacAuthFilter> hmacAuthFilter(VerificationProperties props, Clock clock,
                                                             @Value("${wire.hmac.accept-legacy:true}") boolean acceptLegacy) {
        if (props.sharedSecret() == null || props.sharedSecret().isBlank()) {
            throw new IllegalStateException("wire.verification.shared-secret (SHARED_SECRET) must be set");
        }
        FilterRegistrationBean<HmacAuthFilter> reg =
                new FilterRegistrationBean<>(new HmacAuthFilter(props.sharedSecret(), List.of("/internal/"), clock, acceptLegacy));
        reg.setOrder(10);
        return reg;
    }

    /** Readiness: customer data present (MongoDB reachable AND seeded). */
    @Bean(name = "customerDataHealthIndicator")
    WireHealthCheck customerDataHealthIndicator(WireRepository repo) {
        return new WireHealthCheck() {
            @Override
            public String component() {
                return "customerData";
            }

            @Override
            protected Result check() {
                long n = repo.customerCount();
                return new Result(n > 0, Map.of("customers", n));
            }
        };
    }

    /** Reported only (not in readiness): a clearance outage must not take the console out of the load balancer. */
    @Bean(name = "clearanceHealthIndicator")
    WireHealthCheck clearanceHealthIndicator(ClearanceClient client) {
        return new WireHealthCheck() {
            @Override
            public String component() {
                return "clearance";
            }

            @Override
            protected Result check() {
                ClearanceClient.Response r = client.ledger(1);
                return new Result(r.statusCode() == 200, Map.of("status", r.statusCode()));
            }
        };
    }
}
