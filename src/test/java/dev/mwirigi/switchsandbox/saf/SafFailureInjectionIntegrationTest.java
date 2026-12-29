package dev.mwirigi.switchsandbox.saf;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.ledger.LedgerAccountType;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

class SafFailureInjectionIntegrationTest extends PostgresTestBase {

    @Autowired
    private SafDlqService safDlqService;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void isolateSafQueue() {
        jdbc.sql("UPDATE saf_outbox_messages SET status = 'DELIVERED' WHERE status IN ('PENDING', 'RETRY_SCHEDULED', 'IN_PROGRESS')")
                .update();
    }

    @Test
    void movesExhaustedRetriesToDeadLetteredAndHoldsFundsInSuspenseWithoutAutoReversal() throws Exception {
        String apiKey = "sk_test_saf_dlq_" + UUID.randomUUID();
        UUID merchantId = createFundedMerchant("SAF-DLQ", apiKey, CurrencyCode.EUR, 400_000L);
        long suspenseBefore = ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.EUR);

        ResponseEntity<String> res = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", "idem-saf-dlq-01")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", 75_000L,
                        "currency", "EUR",
                        "beneficiaryCode", "SYNTH-BANK-09",
                        "beneficiaryAccount", "SYNTH-ACCT-9000",
                        "reference", "REF-DLQ-01"
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID transferId = UUID.fromString(mapper.readTree(res.getBody()).get("transferId").asString());

        // Continuous 504 timeout across all 5 attempts
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers")).willReturn(aResponse().withStatus(504)));

        for (int attempt = 1; attempt <= 5; attempt++) {
            jdbc.sql("UPDATE saf_outbox_messages SET next_attempt_at = NOW() - INTERVAL '1 second' WHERE transfer_id = :id")
                    .param("id", transferId).update();
            safDlqService.processDueMessagesOnce();
        }

        String safStatus = jdbc.sql("SELECT status FROM saf_outbox_messages WHERE transfer_id = :id")
                .param("id", transferId).query(String.class).single();
        String transferStatus = jdbc.sql("SELECT status FROM payment_transfers WHERE id = :id")
                .param("id", transferId).query(String.class).single();

        assertThat(safStatus).isEqualTo(SafOutboxStatus.DEAD_LETTERED.name());
        assertThat(transferStatus).isEqualTo(PaymentTransferStatus.SUSPENSE_HOLD.name());

        // Critical OQ-D3 invariant: NO automatic reversal on unknown timeout; funds stay in Clearing Suspense
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.EUR)).isEqualTo(325_000L);
        assertThat(ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.EUR))
                .isEqualTo(suspenseBefore + 75_000L);
        assertThat(ledgerService.verifyAllJournalsBalanced()).isTrue();
    }
}
