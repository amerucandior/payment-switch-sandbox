package dev.mwirigi.switchsandbox;

import dev.mwirigi.switchsandbox.callback.HmacReplayVerifier;
import dev.mwirigi.switchsandbox.ledger.LedgerAccountType;
import dev.mwirigi.switchsandbox.saf.SafDlqService;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * AC-13 Flagship Failure-Injection Proof:
 * Duplicate merchant submit + 2x downstream acquirer 503 outage + SAF retry recovery
 * + duplicate signed mTLS/HMAC SETTLED callback + EOD clearing CSV reconciliation
 * = 0 double charges, 100% balanced double-entry ledger, and 100% EOD match.
 */
class EndToEndFailureInjectionIntegrationTest extends PostgresTestBase {

    @Autowired
    private SafDlqService safDlqService;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void isolateSafQueue() {
        jdbc.sql("UPDATE saf_outbox_messages SET status = 'DELIVERED' WHERE status IN ('PENDING', 'RETRY_SCHEDULED', 'IN_PROGRESS')")
                .update();
    }

    @Test
    void zeroDoubleChargesAndFullEodMatchUnderOutageAndDuplicateRetries() throws Exception {
        String merchantKey = "sk_test_e2e_m_" + UUID.randomUUID();
        String operatorKey = createOperatorKey("sk_test_e2e_op_" + UUID.randomUUID());
        UUID merchantId = createFundedMerchant("E2E", merchantKey, CurrencyCode.KES, 500_000L);

        long settlementBefore = ledgerService.getSystemAccountBalance(LedgerAccountType.SETTLEMENT_CONTROL, CurrencyCode.KES);
        long suspenseBefore = ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.KES);

        // 1. Merchant submits the SAME transfer twice under identical Idempotency-Key
        String idemKey = "idem-e2e-" + UUID.randomUUID();
        Map<String, Object> paymentReq = Map.of(
                "amountMinor", 150_000L,
                "currency", "KES",
                "beneficiaryCode", "SYNTH-BANK-E2E",
                "beneficiaryAccount", "SYNTH-ACCT-7007",
                "reference", "INV-E2E-0001"
        );
        ResponseEntity<String> sub1 = submit(merchantKey, idemKey, paymentReq);
        ResponseEntity<String> sub2 = submit(merchantKey, idemKey, paymentReq);
        assertThat(sub1.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(sub2.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        UUID transferId = UUID.fromString(mapper.readTree(sub1.getBody()).get("transferId").asString());
        assertThat(mapper.readTree(sub2.getBody()).get("transferId").asString()).isEqualTo(transferId.toString());
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.KES)).isEqualTo(350_000L);

        // 2. Downstream WireMock acquirer suffers 2 consecutive 503 outages, then accepts attempt 3
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .inScenario("E2EOutage")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("RETRY_2"));
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .inScenario("E2EOutage")
                .whenScenarioStateIs("RETRY_2")
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("HEALTHY"));
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .inScenario("E2EOutage")
                .whenScenarioStateIs("HEALTHY")
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"acquirerReference\":\"SYNTH-ACQ-E2E-99\"}")));

        for (int attempt = 1; attempt <= 3; attempt++) {
            jdbc.sql("UPDATE saf_outbox_messages SET next_attempt_at = NOW() - INTERVAL '1 second' WHERE transfer_id = :id")
                    .param("id", transferId).update();
            safDlqService.processDueMessagesOnce();
        }
        WIREMOCK.verify(3, postRequestedFor(urlEqualTo("/acquirer/transfers"))
                .withHeader("X-Switch-Transfer-Id", equalTo(transferId.toString())));

        // 3. Synthetic Acquirer delivers the SAME signed SETTLED callback TWICE
        long now = Instant.now().getEpochSecond();
        byte[] cbBytes = mapper.writeValueAsString(Map.of(
                "providerEventId", "evt-e2e-" + UUID.randomUUID(),
                "transferId", transferId.toString(),
                "outcome", "SETTLED",
                "amountMinor", 150_000L,
                "currency", "KES",
                "acquirerReference", "SYNTH-ACQ-E2E-99"
        )).getBytes(StandardCharsets.UTF_8);

        ResponseEntity<String> cb1 = sendCallback(cbBytes, now, "nonce-e2e-1-" + UUID.randomUUID());
        ResponseEntity<String> cb2 = sendCallback(cbBytes, now, "nonce-e2e-2-" + UUID.randomUUID());
        assertThat(cb1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cb2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(cb1.getBody()).get("duplicate").asBoolean()).isFalse();
        assertThat(mapper.readTree(cb2.getBody()).get("duplicate").asBoolean()).isTrue();

        // 4. Verify 0 double charges and 100% double-entry balance integrity
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.KES)).isEqualTo(350_000L);
        assertThat(ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.KES))
                .isEqualTo(suspenseBefore);
        assertThat(ledgerService.getSystemAccountBalance(LedgerAccountType.SETTLEMENT_CONTROL, CurrencyCode.KES))
                .isEqualTo(settlementBefore + 150_000L);
        assertThat(ledgerService.verifyAllJournalsBalanced()).isTrue();

        Integer transferCount = jdbc.sql("SELECT COUNT(*) FROM payment_transfers WHERE merchant_id = :m")
                .param("m", merchantId).query(Integer.class).single();
        assertThat(transferCount).isEqualTo(1);

        // 5. EOD Clearing CSV reconciliation on an isolated settlement date -> 100% RECONCILED_CLEAN
        LocalDate eodDate = LocalDate.of(2026, 7, 20);
        jdbc.sql("UPDATE payment_transfers SET created_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(eodDate.atTime(14, 30).toInstant(ZoneOffset.UTC)))
                .param("id", transferId)
                .update();

        String csv = String.join("\n",
                "transfer_id,acquirer_reference,amount_minor,currency,external_status",
                transferId + ",SYNTH-ACQ-E2E-99,150000,KES,SETTLED"
        );
        String fileName = "eod-e2e-2026-07-20.csv";
        Files.writeString(TEST_DROP_DIR.resolve(fileName), csv, StandardCharsets.UTF_8);

        ResponseEntity<String> reconRes = http.post()
                .uri("/v1/admin/reconciliation/batches")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("fileName", fileName, "settlementDate", eodDate.toString()))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(reconRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode reconJson = mapper.readTree(reconRes.getBody());
        assertThat(reconJson.get("status").asString()).isEqualTo("RECONCILED_CLEAN");
        assertThat(reconJson.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(reconJson.get("discrepancyCount").asInt()).isZero();
    }

    private ResponseEntity<String> submit(String apiKey, String idemKey, Map<String, Object> body) {
        return http.post()
                .uri("/v1/payments")
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
    }

    private ResponseEntity<String> sendCallback(byte[] raw, long ts, String nonce) {
        String sig = HmacReplayVerifier.computeSignatureHex(TEST_HMAC_SECRET, ts, nonce, raw);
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
