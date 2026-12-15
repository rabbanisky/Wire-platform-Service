package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The alert on FAILED wires needs each outcome series to exist, at zero, before the first such wire. */
class OutcomeCountersTest {

    @Test
    void everyOutcomeCounterExistsAtZeroBeforeAnyWire() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        UwtProperties props = new UwtProperties("s", new UwtProperties.Verification("http://x", Duration.ofSeconds(1)),
                new UwtProperties.Outbox(5, Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(30), 20));

        new WireService(mock(WireStore.class), mock(VerificationClient.class), props, registry, Clock.systemUTC(), "test");

        for (String outcome : new String[] {"SETTLED", "REJECTED", "HELD_FOR_REVIEW", "DECLINED", "PENDING_RETRY",
                "FAILED"}) {
            assertThat(registry.get("wire.user.submissions").tag("outcome", outcome).counter().count()).as(outcome).isZero();
        }
        for (String outcome : new String[] {"SETTLED", "REJECTED", "HELD_FOR_REVIEW", "DECLINED", "FAILED"}) {
            assertThat(registry.get("wire.completion").tag("outcome", outcome).timer().count()).as(outcome).isZero();
        }
    }
}
