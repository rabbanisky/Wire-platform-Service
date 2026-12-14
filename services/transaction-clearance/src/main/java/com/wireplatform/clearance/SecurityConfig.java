package com.wireplatform.clearance;

import com.wireplatform.common.security.HmacAuthFilter;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class SecurityConfig {

    /** Every /api/* call must be signed by customer-verification. */
    @Bean
    FilterRegistrationBean<HmacAuthFilter> hmacAuthFilter(ClearanceProperties props, Clock clock,
                                                             @Value("${wire.hmac.accept-legacy:true}") boolean acceptLegacy) {
        if (props.sharedSecret() == null || props.sharedSecret().isBlank()) {
            throw new IllegalStateException("wire.clearance.shared-secret (SHARED_SECRET) must be set");
        }
        FilterRegistrationBean<HmacAuthFilter> reg =
                new FilterRegistrationBean<>(new HmacAuthFilter(props.sharedSecret(), List.of("/api/"), clock, acceptLegacy));
        reg.setOrder(10);
        return reg;
    }
}
