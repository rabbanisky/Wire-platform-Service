package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.mongodb.MongoException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Once a wire is saved, a later database error must not be reported as "not saved". */
class SavedWireTest {

    @Test
    void databaseErrorAfterTheSaveStillReturnsTheWire() {
        WireStore store = mock(WireStore.class);
        when(store.insertReceived(any())).thenAnswer(i -> Optional.of(i.getArgument(0)));
        when(store.claimForSubmit(any(), any())).thenThrow(new MongoException("primary stepped down"));
        UwtProperties props = new UwtProperties("s", new UwtProperties.Verification("http://x", Duration.ofSeconds(1)),
                new UwtProperties.Outbox(5, Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(30), 20));
        WireService service = new WireService(store, mock(VerificationClient.class), props, new SimpleMeterRegistry(),
                Clock.systemUTC(), "test");

        var created = service.create(Wires.request("SAVED-1", "10"), "tester");

        assertThat(created.existing()).isFalse();
        assertThat(created.wire().transactionId()).isEqualTo("SAVED-1");
        assertThat(created.wire().status()).isEqualTo("RECEIVED");
    }
}
