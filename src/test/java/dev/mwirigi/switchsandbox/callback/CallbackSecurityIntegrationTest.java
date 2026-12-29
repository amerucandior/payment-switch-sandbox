package dev.mwirigi.switchsandbox.callback;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CallbackSecurityIntegrationTest extends PostgresTestBase {

    @Autowired
    private PaymentTransitionService transitionService;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void rejectsMissingMtlsBadHmacExpiredTimestampAndReplayedNonce() throws Exception {
        String merchantKey = "sk_test_cbsec_" + UUID.randomUUID();
        createFundedMerchant("CB-SEC", merchantKey, CurrencyCode.KES, 300_000L);

        UUID transferId = createForwardedTransfer(merchantKey, "idem-cbsec-01", 40_000L, "KES");
        long now = Instant.now().getEpochSecond();
        String bodyJson = mapper.writeValueAsString(Map.of(
                "providerEventId", "evt-sec-" + UUID.randomUUID(),
                "transferId", transferId.toString(),
                "outcome", "SETTLED",
                "amountMinor", 40_000L,
                "currency", "KES",
                "acquirerReference", "ACQ-SEC-01"
        ));
        byte[] raw = bodyJson.getBytes(StandardCharsets.UTF_8);

        // 1. Missing mTLS identity -> 401 CALLBACK_MTLS_INVALID
        String nonce1 = "nonce-mtls-missing-01";
        String sig1 = HmacReplayVerifier.computeSignatureHex(TEST_HMAC_SECRET, now, nonce1, raw);
        ResponseEntity<String> noMtls = http.post()
                .uri("/v1/callbacks/acquirer")
                .header("X-Signature", sig1)
                .header("X-Timestamp", String.valueOf(now))
                .header("X-Nonce", nonce1)
                .contentType(MediaType.APPLICATION_JSON)
                .body(raw)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(noMtls.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(mapper.readTree(noMtls.getBody()).get("reason_code").asString()).isEqualTo("CALLBACK_MTLS_INVALID");

        // 2. Invalid HMAC signature -> 401 CALLBACK_SIGNATURE_INVALID
        ResponseEntity<String> badHmac = sendCallback(raw, "0".repeat(64), now, "nonce-bad-hmac-01");
        assertThat(badHmac.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(mapper.readTree(badHmac.getBody()).get("reason_code").asString())
                .isEqualTo("CALLBACK_SIGNATURE_INVALID");

        // 3. Stale timestamp (> 300s) -> 401 CALLBACK_TIMESTAMP_EXPIRED
        long staleTs = now - 350;
        String staleNonce = "nonce-stale-ts-01";
        String staleSig = HmacReplayVerifier.computeSignatureHex(TEST_HMAC_SECRET, staleTs, staleNonce, raw);
        ResponseEntity<String> staleRes = sendCallback(raw, staleSig, staleTs, staleNonce);
        assertThat(staleRes.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(mapper.readTree(staleRes.getBody()).get("reason_code").asString())
                .isEqualTo("CALLBACK_TIMESTAMP_EXPIRED");

        // 4. Valid call succeeds, then replaying same nonce with a DIFFERENT event ID -> 409 CALLBACK_NONCE_REPLAYED
        String sharedNonce = "nonce-replay-" + UUID.randomUUID();
        String validSig = HmacReplayVerifier.computeSignatureHex(TEST_HMAC_SECRET, now, sharedNonce, raw);
        ResponseEntity<String> firstOk = sendCallback(raw, validSig, now, sharedNonce);
        assertThat(firstOk.getStatusCode()).isEqualTo(HttpStatus.OK);

        UUID transferId2 = createForwardedTransfer(merchantKey, "idem-cbsec-02", 40_000L, "KES");
        String bodyJson2 = mapper.writeValueAsString(Map.of(
                "providerEventId", "evt-sec-replay-" + UUID.randomUUID(),
                "transferId", transferId2.toString(),
                "outcome", "SETTLED",
                "amountMinor", 40_000L,
                "currency", "KES",
                "acquirerReference", "ACQ-SEC-02"
        ));
        byte[] raw2 = bodyJson2.getBytes(StandardCharsets.UTF_8);
        String replaySig = HmacReplayVerifier.computeSignatureHex(TEST_HMAC_SECRET, now, sharedNonce, raw2);
        ResponseEntity<String> replayedNonce = sendCallback(raw2, replaySig, now, sharedNonce);
        assertThat(replayedNonce.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mapper.readTree(replayedNonce.getBody()).get("reason_code").asString())
                .isEqualTo("CALLBACK_NONCE_REPLAYED");
    }

    private UUID createForwardedTransfer(String merchantKey, String idemKey, long amount, String currency) throws Exception {
        ResponseEntity<String> created = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", merchantKey)
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", amount,
                        "currency", currency,
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-1111",
                        "reference", "REF-" + idemKey
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        UUID id = UUID.fromString(mapper.readTree(created.getBody()).get("transferId").asString());
        transitionService.markForwarded(id, "ACQ-FWD-" + idemKey);
        return id;
    }

    private ResponseEntity<String> sendCallback(byte[] raw, String sig, long ts, String nonce) {
        return http.post()
                .uri("/v1/callbacks/acquirer")
                .header("X-Client-Cert-Fingerprint", TEST_CERT_FINGERPRINT)
                .header("X-Client-Cert-Subject", TEST_CERT_SUBJECT)
                .header("X-Signature", sig)
                .header("X-Timestamp", String.valueOf(ts))
                .header("X-Nonce", nonce)
                .contentType(MediaType.APPLICATION_JSON)
                .body(raw)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
    }
}
