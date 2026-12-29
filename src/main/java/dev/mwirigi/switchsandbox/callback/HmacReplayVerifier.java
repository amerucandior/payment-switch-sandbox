package dev.mwirigi.switchsandbox.callback;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Pure constant-time HMAC-SHA256 + timestamp replay-window verifier (BR-10, TB-3).
 */
public final class HmacReplayVerifier {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final HexFormat HEX = HexFormat.of();

    private HmacReplayVerifier() {
    }

    public static String computeSignatureHex(String secret, long timestampEpoch, String nonce, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            mac.update((timestampEpoch + "." + nonce + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            return HEX.formatHex(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature", e);
        }
    }

    public static long verify(
            String secret,
            long replayWindowSeconds,
            long nowEpochSeconds,
            String timestampHeader,
            String nonce,
            String providedSignatureHex,
            byte[] rawBody
    ) {
        if (nonce == null || nonce.isBlank() || nonce.length() < 8 || nonce.length() > 128) {
            throw DomainException.badRequest(
                    ReasonCode.VALIDATION_ERROR,
                    "Header X-Nonce must be 8 to 128 non-blank characters."
            );
        }
        long timestampEpoch;
        try {
            timestampEpoch = Long.parseLong(timestampHeader != null ? timestampHeader.trim() : "");
        } catch (NumberFormatException ex) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_TIMESTAMP_EXPIRED,
                    "Header X-Timestamp must be a valid Unix epoch seconds integer."
            );
        }

        if (Math.abs(nowEpochSeconds - timestampEpoch) > replayWindowSeconds) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_TIMESTAMP_EXPIRED,
                    "Callback timestamp is outside the allowed +/- " + replayWindowSeconds + "s replay window."
            );
        }

        if (providedSignatureHex == null || providedSignatureHex.trim().length() != 64) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_SIGNATURE_INVALID,
                    "Callback HMAC-SHA256 signature is missing or malformed."
            );
        }

        String expectedHex = computeSignatureHex(secret, timestampEpoch, nonce.trim(), rawBody);
        byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = providedSignatureHex.trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_SIGNATURE_INVALID,
                    "Callback HMAC-SHA256 signature verification failed."
            );
        }
        return timestampEpoch;
    }
}
