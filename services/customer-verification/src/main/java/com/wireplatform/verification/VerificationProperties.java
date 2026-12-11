package com.wireplatform.verification;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Decision policy and downstream settings (wire.verification.*). Defaults match the Python config.py. */
@ConfigurationProperties("wire.verification")
public record VerificationProperties(
        String sharedSecret,
        BigDecimal hardLimit,
        int reviewScore,
        int declineScore,
        int offHoursStart,
        int offHoursEnd,
        List<String> highRiskCountries,
        Clearance clearance) {

    public record Clearance(String url, Duration timeout, int retries) {
    }

    public Set<String> highRiskSet() {
        return highRiskCountries == null ? Set.of()
                : highRiskCountries.stream().map(s -> s.trim().toUpperCase()).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public static VerificationProperties defaults() {
        return new VerificationProperties("s", new BigDecimal("50000"), 30, 70, 22, 6, List.of("KP", "IR", "MM"),
                new Clearance("http://localhost:8083", Duration.ofSeconds(3), 2));
    }
}
