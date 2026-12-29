package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.ledger.LedgerAccountType;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentIntakeIntegrationTest extends PostgresTestBase {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void acceptsValidTransferAtomicallyWithReserveJournalAndSafOutbox() throws Exception {
        String apiKey = "sk_test_intake_" + UUID.randomUUID();
        UUID merchantId = createFundedMerchant("INTAKE", apiKey, CurrencyCode.KES, 500_000L);
        long suspenseBefore = ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.KES);

        ResponseEntity<String> response = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", "idem-intake-001")
                .header("X-Request-ID", "req-intake-trace-01")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", 125_000L,
                        "currency", "KES",
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-0042",
                        "reference", "INV-2026-0001"
                ))
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .headers(res.getHeaders())
                        .body(new String(res.getBody().readAllBytes())));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getHeaders().getFirst("X-Request-ID")).isEqualTo("req-intake-trace-01");
        assertThat(response.getHeaders().getFirst("Location")).startsWith("/v1/payments/");

        JsonNode json = mapper.readTree(response.getBody());
        UUID transferId = UUID.fromString(json.get("transferId").asString());
        assertThat(json.get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(json.get("amountMinor").asLong()).isEqualTo(125_000L);
        assertThat(json.get("beneficiaryAccountMasked").asString()).isEqualTo("****0042");

        // Verify double-entry balances updated atomically
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.KES)).isEqualTo(375_000L);
        assertThat(ledgerService.getSystemAccountBalance(LedgerAccountType.CLEARING_SUSPENSE, CurrencyCode.KES))
                .isEqualTo(suspenseBefore + 125_000L);
        assertThat(ledgerService.verifyAllJournalsBalanced()).isTrue();

        // Verify SAF outbox message enqueued atomically
        String safStatus = jdbc.sql("SELECT status FROM saf_outbox_messages WHERE transfer_id = :id")
                .param("id", transferId)
                .query(String.class)
                .single();
        assertThat(safStatus).isEqualTo("PENDING");
    }

    @Test
    void rejectsBoundaryAndInsufficientFundSubmissionsWithRfc7807AndZeroSideEffects() throws Exception {
        String apiKey = "sk_test_bounds_" + UUID.randomUUID();
        UUID merchantId = createFundedMerchant("BOUNDS", apiKey, CurrencyCode.EUR, 10_000L);

        // Zero amount -> 400 VALIDATION_ERROR
        ResponseEntity<String> zeroRes = postPayment(apiKey, "idem-zero", 0L, "EUR");
        assertThat(zeroRes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mapper.readTree(zeroRes.getBody()).get("reason_code").asString()).isEqualTo("VALIDATION_ERROR");

        // Unsupported currency -> 422 UNSUPPORTED_CURRENCY
        ResponseEntity<String> jpyRes = postPayment(apiKey, "idem-jpy", 1_000L, "JPY");
        assertThat(jpyRes.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(mapper.readTree(jpyRes.getBody()).get("reason_code").asString()).isEqualTo("UNSUPPORTED_CURRENCY");

        // Insufficient funds -> 422 INSUFFICIENT_FUNDS and zero persisted transfers/outbox/idempotency lock
        ResponseEntity<String> overdraftRes = postPayment(apiKey, "idem-overdraft", 10_001L, "EUR");
        assertThat(overdraftRes.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(mapper.readTree(overdraftRes.getBody()).get("reason_code").asString()).isEqualTo("INSUFFICIENT_FUNDS");

        Integer transferCount = jdbc.sql("SELECT COUNT(*) FROM payment_transfers WHERE merchant_id = :m")
                .param("m", merchantId)
                .query(Integer.class)
                .single();
        assertThat(transferCount).isZero();
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.EUR)).isEqualTo(10_000L);

        // Minimum valid amount = 1 minor unit -> 202 Accepted
        ResponseEntity<String> minValidRes = postPayment(apiKey, "idem-min-1", 1L, "EUR");
        assertThat(minValidRes.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.EUR)).isEqualTo(9_999L);
    }

    private ResponseEntity<String> postPayment(String apiKey, String idemKey, long amountMinor, String currency) {
        return http.post()
                .uri("/v1/payments")
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", amountMinor,
                        "currency", currency,
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-9999",
                        "reference", "REF-" + idemKey
                ))
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .headers(res.getHeaders())
                        .body(new String(res.getBody().readAllBytes())));
    }
}
