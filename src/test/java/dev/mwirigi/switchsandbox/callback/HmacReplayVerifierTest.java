package dev.mwirigi.switchsandbox.callback;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HmacReplayVerifierTest {

    private static final String SECRET = "synthetic-unit-test-hmac-secret-0123456789abcdef";

    @Test
    void verifiesValidSignatureWithinReplayWindow() {
        byte[] body = "{\"event\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        long now = 1_767_000_000L;
        String nonce = "nonce-12345678";
        String sig = HmacReplayVerifier.computeSignatureHex(SECRET, now - 120, nonce, body);

        long verifiedTs = HmacReplayVerifier.verify(SECRET, 300, now, String.valueOf(now - 120), nonce, sig, body);
        assertThat(verifiedTs).isEqualTo(now - 120);
    }

    @Test
    void rejectsExpiredOrFarFutureTimestamp() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long now = 1_767_000_000L;
        String nonce = "nonce-expired-01";
        String sigOld = HmacReplayVerifier.computeSignatureHex(SECRET, now - 301, nonce, body);

        assertThatThrownBy(() -> HmacReplayVerifier.verify(
                SECRET, 300, now, String.valueOf(now - 301), nonce, sigOld, body))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.CALLBACK_TIMESTAMP_EXPIRED);
    }

    @Test
    void rejectsTamperedBodyOrWrongSignature() {
        byte[] original = "{\"amountMinor\":1000}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"amountMinor\":9999}".getBytes(StandardCharsets.UTF_8);
        long now = 1_767_000_000L;
        String nonce = "nonce-tamper-01";
        String sig = HmacReplayVerifier.computeSignatureHex(SECRET, now, nonce, original);

        assertThatThrownBy(() -> HmacReplayVerifier.verify(
                SECRET, 300, now, String.valueOf(now), nonce, sig, tampered))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.CALLBACK_SIGNATURE_INVALID);
    }
}
