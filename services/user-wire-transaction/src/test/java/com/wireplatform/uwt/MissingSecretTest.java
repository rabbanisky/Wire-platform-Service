package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class MissingSecretTest {

    @Test
    void appOneRefusesToStartWithoutASecret() {
        UwtProperties props = new UwtProperties("", new UwtProperties.Verification("http://x", Duration.ofSeconds(1)),
                new UwtProperties.Outbox(5, Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(30), 20));
        assertThatThrownBy(() -> new VerificationClient(RestClient.builder(), props, Clock.systemUTC()))
                .hasMessageContaining("SHARED_SECRET");
    }
}
