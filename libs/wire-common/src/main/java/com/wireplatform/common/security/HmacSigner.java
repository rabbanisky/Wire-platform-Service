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
 * <p>{@code X-Signature-V2} = hex(HMAC-SHA256(secret, "v2\n" + method + "\n" + path?query + "\n" + timestamp + "."
 * + body)), so a signature is good for one method and path only. {@code X-Signature} is the older form,
 * timestamp.body, still sent so that a copy not yet upgraded accepts the call. The receiver rejects unsigned,
 * tampered or stale requests (clock skew larger than the tolerance window).
 */
public final class HmacSigner {

    public static final String HEADER_TIMESTAMP = "X-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Signature";
    public static final String HEADER_SIGNATURE_V2 = "X-Signature-V2";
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

    /** The request line a v2 signature is bound to, placed in front of the signed timestamp. */
    private static String bound(String method, String pathAndQuery, String timestamp) {
        return "v2\n" + method + "\n" + pathAndQuery + "\n" + timestamp;
    }

    public static boolean verifyV2(String secret, String signature, String timestamp, String method,
                                   String pathAndQuery, byte[] body, long nowEpochSeconds, long toleranceSeconds) {
        return fresh(timestamp, nowEpochSeconds, toleranceSeconds)
                && matches(sign(secret, bound(method, pathAndQuery, timestamp), body), signature);
    }

    public static boolean verify(String secret, String signature, String timestamp, byte[] body,
                                 long nowEpochSeconds, long toleranceSeconds) {
        return fresh(timestamp, nowEpochSeconds, toleranceSeconds) && matches(sign(secret, timestamp, body), signature);
    }

    private static boolean fresh(String timestamp, long nowEpochSeconds, long toleranceSeconds) {
        if (timestamp == null || timestamp.isBlank()) {
            return false;
        }
        double ts;
        try {
            ts = Double.parseDouble(timestamp.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        return !Double.isNaN(ts) && Math.abs(nowEpochSeconds - ts) <= toleranceSeconds;
    }

    private static boolean matches(String expected, String signature) {
        return signature != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().getBytes(StandardCharsets.UTF_8));
    }

    /** Both signature forms for an outgoing request. */
    public static Map<String, String> headers(String secret, String method, String pathAndQuery, byte[] body,
                                              long nowEpochSeconds) {
        String ts = Long.toString(nowEpochSeconds);
        return Map.of(HEADER_TIMESTAMP, ts, HEADER_SIGNATURE, sign(secret, ts, body),
                HEADER_SIGNATURE_V2, sign(secret, bound(method, pathAndQuery, ts), body));
    }

    /** Older form only: not bound to a method or path. */
    public static Map<String, String> headers(String secret, byte[] body, long nowEpochSeconds) {
        String ts = Long.toString(nowEpochSeconds);
        return Map.of(HEADER_TIMESTAMP, ts, HEADER_SIGNATURE, sign(secret, ts, body));
    }
}
