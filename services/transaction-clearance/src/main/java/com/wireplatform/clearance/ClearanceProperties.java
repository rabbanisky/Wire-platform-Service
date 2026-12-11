package com.wireplatform.clearance;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settlement policy (wire.clearance.*), tunable through the ConfigMap. Defaults match the Python config.py. */
@ConfigurationProperties("wire.clearance")
public record ClearanceProperties(
        String sharedSecret,
        BigDecimal hardLimit,
        int maxUpstreamRisk,
        BigDecimal dailyCap,
        BigDecimal structuringLow,
        BigDecimal structuringHigh,
        int structuringCount,
        long windowSeconds) {

    public static ClearanceProperties defaults(String secret) {
        return new ClearanceProperties(secret, new BigDecimal("50000"), 30, new BigDecimal("100000"),
                new BigDecimal("8000"), new BigDecimal("9999.99"), 3, 86_400);
    }
}
