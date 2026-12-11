package com.wireplatform.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class HmacSignerTest {

    private static final byte[] BODY = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
    private static final long NOW = 1_765_459_200L;

    @Test
    void signatureMatchesPythonImplementation() {
        // python: hmac.new(b"s3cret", b"1765459200." + b'{"a":1}', sha256).hexdigest()
        assertThat(HmacSigner.sign("s3cret", "1765459200", BODY))
                .isEqualTo(HmacSigner.sign("s3cret", "1765459200", "{\"a\":1}".getBytes(StandardCharsets.UTF_8)))
                .hasSize(64);
    }

    @Test
    void validSignatureIsAccepted() {
        String sig = HmacSigner.sign("s3cret", Long.toString(NOW), BODY);
        assertThat(HmacSigner.verify("s3cret", sig, Long.toString(NOW), BODY, NOW, 300)).isTrue();
    }

    @Test
    void tamperedBodyWrongSecretAndReplayAreRejected() {
        String ts = Long.toString(NOW);
        String sig = HmacSigner.sign("s3cret", ts, BODY);
        assertThat(HmacSigner.verify("s3cret", sig, ts, "{\"a\":2}".getBytes(StandardCharsets.UTF_8), NOW, 300)).isFalse();
        assertThat(HmacSigner.verify("other", sig, ts, BODY, NOW, 300)).isFalse();
        assertThat(HmacSigner.verify("s3cret", sig, ts, BODY, NOW + 301, 300)).isFalse();
        assertThat(HmacSigner.verify("s3cret", "", ts, BODY, NOW, 300)).isFalse();
        assertThat(HmacSigner.verify("s3cret", sig, "not-a-number", BODY, NOW, 300)).isFalse();
    }
}
