package com.wireplatform.common.security;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 request signing for service-to-service calls (port of common/security.py).
 *
 * <p>signature = hex(HMAC-SHA256(secret, timestamp + "." + body)), sent as {@code X-Timestamp} and
 * {@code X-Signature}. The receiver rejects unsigned, tampered or replayed requests (clock skew larger
 * than the tolerance window).
 */
public final class HmacSigner {

    public static final String HEADER_TIMESTAMP = "X-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Signature";
    public static final long TOLERANCE_SECONDS = 300;

    private HmacSigner() {
    }

    public static String sign(String secret, String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(timestamp.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            if (body != null) {
                mac.update(body);
            }
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static boolean verify(String secret, String signature, String timestamp, byte[] body,
                                 long nowEpochSeconds, long toleranceSeconds) {
        if (signature == null || signature.isBlank() || timestamp == null || timestamp.isBlank()) {
            return false;
        }
        double ts;
        try {
            ts = Double.parseDouble(timestamp.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Double.isNaN(ts) || Math.abs(nowEpochSeconds - ts) > toleranceSeconds) {
            return false;
        }
        byte[] expected = sign(secret, timestamp, body).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, signature.trim().getBytes(StandardCharsets.UTF_8));
    }

    public static Map<String, String> headers(String secret, byte[] body, long nowEpochSeconds) {
        String ts = Long.toString(nowEpochSeconds);
        return Map.of(HEADER_TIMESTAMP, ts, HEADER_SIGNATURE, sign(secret, ts, body));
    }
}
