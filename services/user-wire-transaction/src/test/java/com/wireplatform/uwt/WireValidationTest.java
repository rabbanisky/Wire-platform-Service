package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.wireplatform.uwt.WireModels.CreateWire;
import com.wireplatform.uwt.WireModels.InvalidWireException;
import com.wireplatform.uwt.WireModels.Location;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class WireValidationTest {

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-11T17:00:00Z"), ZoneOffset.UTC);
    private final UwtProperties props = new UwtProperties("s", new UwtProperties.Verification("http://x", Duration.ofSeconds(1)),
            new UwtProperties.Outbox(5, Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(30), 20));
    private final WireService service = new WireService(null, null, props, new SimpleMeterRegistry(), clock, "us-central1");

    private static CreateWire wire(String id, String cid, String amount, String country, String ts) {
        return new CreateWire(id, cid, amount == null ? null : new BigDecimal(amount), null, new Location(" Calgary ", country), ts);
    }

    @Test
    void validWireIsNormalisedAndGetsAnId() {
        var w = service.validate(wire(null, " C1001 ", "2500.005", "ca", "2026-12-08T10:15:00-07:00"), "alice@example.com");
        assertThat(w.transactionId()).matches("UWT-20261211170000-[0-9A-F]{8}");
        assertThat(w.customerId()).isEqualTo("C1001");
        assertThat(w.transAmount()).isEqualByComparingTo("2500.00");
        assertThat(w.currency()).isEqualTo("CAD");
        assertThat(w.location()).isEqualTo(new Location("Calgary", "CA"));
        assertThat(w.status()).isEqualTo("RECEIVED");
        assertThat(w.submittedBy()).isEqualTo("alice@example.com");
        assertThat(w.region()).isEqualTo("us-central1");
    }

    @Test
    void clientSuppliedIdIsKeptAsIdempotencyKey() {
        assertThat(service.validate(wire("T-0001", "C1", "1", "CA", "2026-12-08T10:15:00Z"), "u").transactionId()).isEqualTo("T-0001");
        assertThatThrownBy(() -> service.validate(wire("bad id!", "C1", "1", "CA", "2026-12-08T10:15:00Z"), "u"))
                .isInstanceOf(InvalidWireException.class).hasMessageContaining("transaction_id");
    }

    @Test
    void oversizedValuesAreRejectedBeforeAnyArithmetic() {
        String ts = "2026-12-08T10:15:00Z";
        assertThatThrownBy(() -> service.validate(wire(null, "C1", "1e10000000", "CA", ts), "u"))
                .isInstanceOf(InvalidWireException.class).hasMessageContaining("trans_amount");
        assertThatThrownBy(() -> service.validate(wire(null, "C".repeat(65), "1", "CA", ts), "u")).hasMessageContaining("customer_id");
        assertThatThrownBy(() -> service.validate(wire(null, "C1", "1", "CA", "2".repeat(41)), "u")).hasMessageContaining("timestamp");
        assertThatThrownBy(() -> service.validate(new CreateWire(null, "C1", BigDecimal.ONE, "DOLLARS",
                new Location("Calgary", "CA"), ts), "u")).hasMessageContaining("currency");
        assertThatThrownBy(() -> service.validate(new CreateWire(null, "C1", BigDecimal.ONE, null,
                new Location("x".repeat(101), "CA"), ts), "u")).hasMessageContaining("city");
    }

    @Test
    void missingOrBadFieldsAreRejected() {
        assertThatThrownBy(() -> service.validate(null, "u")).isInstanceOf(InvalidWireException.class);
        assertThatThrownBy(() -> service.validate(wire(null, "", "1", "CA", "2026-12-08T10:15:00Z"), "u")).hasMessageContaining("customer_id");
        assertThatThrownBy(() -> service.validate(wire(null, "C1", null, "CA", "2026-12-08T10:15:00Z"), "u")).hasMessageContaining("trans_amount");
        assertThatThrownBy(() -> service.validate(wire(null, "C1", "1", "CAN", "2026-12-08T10:15:00Z"), "u")).hasMessageContaining("country");
        assertThatThrownBy(() -> service.validate(wire(null, "C1", "1", "CA", "tomorrow"), "u")).hasMessageContaining("ISO-8601");
    }
}
