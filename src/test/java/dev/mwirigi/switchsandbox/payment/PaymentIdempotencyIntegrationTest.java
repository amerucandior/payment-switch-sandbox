package dev.mwirigi.switchsandbox.payment;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentIdempotencyIntegrationTest extends PostgresTestBase {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void enforcesExactReplayPayloadHashConflictInFlightLockAndCrossMerchantIsolation() throws Exception {
        String keyA = "sk_test_idem_a_" + UUID.randomUUID();
        String keyB = "sk_test_idem_b_" + UUID.randomUUID();
        UUID merchantA = createFundedMerchant("IDEM-A", keyA, CurrencyCode.USD, 500_000L);
        UUID merchantB = createFundedMerchant("IDEM-B", keyB, CurrencyCode.USD, 500_000L);

        String sharedKey = "idem-shared-" + UUID.randomUUID();
        Map<String, Object> payload1 = Map.of(
                "amountMinor", 50_000L,
                "currency", "USD",
                "beneficiaryCode", "SYNTH-BANK-02",
                "beneficiaryAccount", "SYNTH-ACCT-1234",
                "reference", "INV-IDEM-01"
        );

        // 1. First submit succeeds
        ResponseEntity<String> first = post(keyA, sharedKey, payload1);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        String transferIdA = mapper.readTree(first.getBody()).get("transferId").asString();

        // 2. Exact retry replays same transferId with 0 extra debits
        ResponseEntity<String> replay = post(keyA, sharedKey, payload1);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(mapper.readTree(replay.getBody()).get("transferId").asString()).isEqualTo(transferIdA);
        assertThat(ledgerService.getMerchantAvailableBalance(merchantA, CurrencyCode.USD)).isEqualTo(450_000L);

        // 3. Same key with altered amount -> 422 IDEMPOTENCY_PAYLOAD_MISMATCH
        Map<String, Object> tamperedPayload = Map.of(
                "amountMinor", 55_000L,
                "currency", "USD",
                "beneficiaryCode", "SYNTH-BANK-02",
                "beneficiaryAccount", "SYNTH-ACCT-1234",
                "reference", "INV-IDEM-01"
        );
        ResponseEntity<String> mismatch = post(keyA, sharedKey, tamperedPayload);
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(mapper.readTree(mismatch.getBody()).get("reason_code").asString())
                .isEqualTo("IDEMPOTENCY_PAYLOAD_MISMATCH");

        // 4. Cross-merchant isolation: merchantB using same key gets independent transfer
        ResponseEntity<String> merchantBRes = post(keyB, sharedKey, payload1);
        assertThat(merchantBRes.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        String transferIdB = mapper.readTree(merchantBRes.getBody()).get("transferId").asString();
        assertThat(transferIdB).isNotEqualTo(transferIdA);
        assertThat(ledgerService.getMerchantAvailableBalance(merchantB, CurrencyCode.USD)).isEqualTo(450_000L);

        // 5. Simulated in-flight lock returns 409 IDEMPOTENCY_IN_FLIGHT
        String inFlightKey = "idem-inflight-" + UUID.randomUUID();
        String expectedHash = Sha256Util.sha256Hex("50000|USD|SYNTH-BANK-02|SYNTH-ACCT-1234|INV-IDEM-01");
        jdbc.sql("""
                INSERT INTO idempotency_records (id, merchant_id, endpoint, idempotency_key, request_hash_sha256, status)
                VALUES (:id, :m, 'POST /v1/payments', :k, :h, 'IN_PROGRESS')
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("m", merchantA)
                .param("k", inFlightKey)
                .param("h", expectedHash)
                .update();

        ResponseEntity<String> inFlightRes = post(keyA, inFlightKey, payload1);
        assertThat(inFlightRes.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        JsonNode err = mapper.readTree(inFlightRes.getBody());
        assertThat(err.get("reason_code").asString()).isEqualTo("IDEMPOTENCY_IN_FLIGHT");
    }

    private ResponseEntity<String> post(String apiKey, String idemKey, Map<String, Object> body) {
        return http.post()
                .uri("/v1/payments")
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .headers(res.getHeaders())
                        .body(new String(res.getBody().readAllBytes())));
    }
}
