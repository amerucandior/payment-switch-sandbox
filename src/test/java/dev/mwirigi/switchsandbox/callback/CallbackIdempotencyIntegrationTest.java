package dev.mwirigi.switchsandbox.callback;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.ledger.LedgerAccountType;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CallbackIdempotencyIntegrationTest extends PostgresTestBase {

    @Autowired
    private PaymentTransitionService transitionService;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void deduplicatesSettlementOnceRejectsConflictingDeclineAndAutoReversesValidDecline() throws Exception {
        String merchantKey = "sk_test_cbidem_" + UUID.randomUUID();
        UUID merchantId = createFundedMerchant("CB-IDEM", merchantKey, CurrencyCode.USD, 500_000L);
        long settlementBefore = ledgerService.getSystemAccountBalance(LedgerAccountType.SETTLEMENT_CONTROL, CurrencyCode.USD);
        long suspenseBefore = ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.USD);

        // Transfer 1: SETTLED twice -> exactly one clearing posting
        UUID t1 = createForwardedTransfer(merchantKey, "idem-cb-t1", 100_000L, "USD");
        long now = Instant.now().getEpochSecond();
        String eventId1 = "evt-settle-" + UUID.randomUUID();
        byte[] settleBody = mapper.writeValueAsString(Map.of(
                "providerEventId", eventId1,
                "transferId", t1.toString(),
                "outcome", "SETTLED",
                "amountMinor", 100_000L,
                "currency", "USD",
                "acquirerReference", "ACQ-SET-01"
        )).getBytes(StandardCharsets.UTF_8);

        String nonce1 = "nonce-settle-1-" + UUID.randomUUID();
        ResponseEntity<String> firstSettle = sendSignedCallback(settleBody, now, nonce1);
        assertThat(firstSettle.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode ack1 = mapper.readTree(firstSettle.getBody());
        assertThat(ack1.get("transferStatus").asString()).isEqualTo("SETTLED");
        assertThat(ack1.get("duplicate").asBoolean()).isFalse();

        // Duplicate delivery of same providerEventId (even with fresh nonce) -> 200 OK duplicate=true, 0 extra postings
        String nonce1Dup = "nonce-settle-dup-" + UUID.randomUUID();
        ResponseEntity<String> dupSettle = sendSignedCallback(settleBody, now, nonce1Dup);
        assertThat(dupSettle.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(dupSettle.getBody()).get("duplicate").asBoolean()).isTrue();

        assertThat(ledgerService.getSystemAccountBalance(LedgerAccountType.SETTLEMENT_CONTROL, CurrencyCode.USD))
                .isEqualTo(settlementBefore + 100_000L);
        assertThat(ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.USD))
                .isEqualTo(suspenseBefore);

        // Conflicting DECLINED callback for already SETTLED transfer -> 409 INVALID_STATE_TRANSITION
        byte[] conflictDecline = mapper.writeValueAsString(Map.of(
                "providerEventId", "evt-conflict-" + UUID.randomUUID(),
                "transferId", t1.toString(),
                "outcome", "DECLINED",
                "amountMinor", 100_000L,
                "currency", "USD",
                "reason", "Late conflicting decline"
        )).getBytes(StandardCharsets.UTF_8);
        ResponseEntity<String> conflictRes = sendSignedCallback(conflictDecline, now, "nonce-conflict-" + UUID.randomUUID());
        assertThat(conflictRes.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mapper.readTree(conflictRes.getBody()).get("reason_code").asString())
                .isEqualTo("INVALID_STATE_TRANSITION");

        // Transfer 2: Valid DECLINED callback -> auto-reversed back to Merchant Operating
        UUID t2 = createForwardedTransfer(merchantKey, "idem-cb-t2", 60_000L, "USD");
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.USD)).isEqualTo(340_000L);

        byte[] declineBody = mapper.writeValueAsString(Map.of(
                "providerEventId", "evt-decline-" + UUID.randomUUID(),
                "transferId", t2.toString(),
                "outcome", "DECLINED",
                "amountMinor", 60_000L,
                "currency", "USD",
                "reason", "Beneficiary account closed"
        )).getBytes(StandardCharsets.UTF_8);
        ResponseEntity<String> declineRes = sendSignedCallback(declineBody, now, "nonce-decline-" + UUID.randomUUID());
        assertThat(declineRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(declineRes.getBody()).get("transferStatus").asString()).isEqualTo("REVERSED");

        // Funds fully restored to 400_000 (500_000 - 100_000 settled)
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.USD)).isEqualTo(400_000L);
        assertThat(ledgerService.verifyAllJournalsBalanced()).isTrue();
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
                        "beneficiaryCode", "SYNTH-BANK-02",
                        "beneficiaryAccount", "SYNTH-ACCT-2222",
                        "reference", "REF-" + idemKey
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        UUID id = UUID.fromString(mapper.readTree(created.getBody()).get("transferId").asString());
        transitionService.markForwarded(id, "ACQ-FWD-" + idemKey);
        return id;
    }

    private ResponseEntity<String> sendSignedCallback(byte[] raw, long ts, String nonce) {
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
