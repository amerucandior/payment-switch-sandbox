package dev.mwirigi.switchsandbox.saf;

import dev.mwirigi.switchsandbox.PostgresTestBase;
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
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

class SafWorkerIntegrationTest extends PostgresTestBase {

    @Autowired
    private SafDlqService safDlqService;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void isolateSafQueue() {
        jdbc.sql("UPDATE saf_outbox_messages SET status = 'DELIVERED' WHERE status IN ('PENDING', 'RETRY_SCHEDULED', 'IN_PROGRESS')")
                .update();
    }

    @Test
    void recoversAfterTransient503OutageAndDeliversWithConsistentSwitchTransferHeader() throws Exception {
        String apiKey = "sk_test_saf_rec_" + UUID.randomUUID();
        createFundedMerchant("SAF-REC", apiKey, CurrencyCode.KES, 500_000L);

        UUID transferId = submitPayment(apiKey, "idem-saf-rec-01", 80_000L, "KES");

        // Attempt 1 & 2 return 503; Attempt 3 returns 202 ACK
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .inScenario("OutageRecovery")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("ATTEMPT_2"));
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .inScenario("OutageRecovery")
                .whenScenarioStateIs("ATTEMPT_2")
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("RECOVERED"));
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .inScenario("OutageRecovery")
                .whenScenarioStateIs("RECOVERED")
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"acquirerReference\":\"SYNTH-ACQ-RECOVERED-01\"}")));

        // Attempt 1 -> RETRY_SCHEDULED
        assertThat(safDlqService.processDueMessagesOnce()).isGreaterThanOrEqualTo(1);
        assertThat(safStatus(transferId)).isEqualTo("RETRY_SCHEDULED");
        forceDueNow(transferId);

        // Attempt 2 -> RETRY_SCHEDULED
        safDlqService.processDueMessagesOnce();
        assertThat(safStatus(transferId)).isEqualTo("RETRY_SCHEDULED");
        forceDueNow(transferId);

        // Attempt 3 -> DELIVERED & PaymentTransfer -> FORWARDED
        safDlqService.processDueMessagesOnce();
        assertThat(safStatus(transferId)).isEqualTo("DELIVERED");
        assertThat(transferStatus(transferId)).isEqualTo(PaymentTransferStatus.FORWARDED.name());

        WIREMOCK.verify(3, postRequestedFor(urlEqualTo("/acquirer/transfers"))
                .withHeader("X-Switch-Transfer-Id", equalTo(transferId.toString())));
    }

    @Test
    void failsFastOnPermanent422RejectionAndAutoReversesMerchantReserve() throws Exception {
        String apiKey = "sk_test_saf_422_" + UUID.randomUUID();
        UUID merchantId = createFundedMerchant("SAF-422", apiKey, CurrencyCode.USD, 300_000L);

        UUID transferId = submitPayment(apiKey, "idem-saf-422-01", 45_000L, "USD");
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.USD)).isEqualTo(255_000L);

        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers"))
                .willReturn(aResponse().withStatus(422).withBody("{\"error\":\"INVALID_BENEFICIARY\"}")));

        safDlqService.processDueMessagesOnce();

        assertThat(safStatus(transferId)).isEqualTo("FAILED_PERMANENT");
        assertThat(transferStatus(transferId)).isEqualTo(PaymentTransferStatus.REVERSED.name());
        // Full 300_000 balance restored via compensating reversal journal
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.USD)).isEqualTo(300_000L);
        assertThat(ledgerService.verifyAllJournalsBalanced()).isTrue();

        WIREMOCK.verify(1, postRequestedFor(urlEqualTo("/acquirer/transfers"))
                .withHeader("X-Switch-Transfer-Id", equalTo(transferId.toString())));
    }

    private UUID submitPayment(String apiKey, String idemKey, long amount, String currency) throws Exception {
        ResponseEntity<String> res = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", amount,
                        "currency", currency,
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-4321",
                        "reference", "REF-" + idemKey
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        return UUID.fromString(mapper.readTree(res.getBody()).get("transferId").asString());
    }

    private String safStatus(UUID transferId) {
        return jdbc.sql("SELECT status FROM saf_outbox_messages WHERE transfer_id = :id")
                .param("id", transferId).query(String.class).single();
    }

    private String transferStatus(UUID transferId) {
        return jdbc.sql("SELECT status FROM payment_transfers WHERE id = :id")
                .param("id", transferId).query(String.class).single();
    }

    private void forceDueNow(UUID transferId) {
        jdbc.sql("UPDATE saf_outbox_messages SET next_attempt_at = NOW() - INTERVAL '1 second' WHERE transfer_id = :id")
                .param("id", transferId).update();
    }
}
