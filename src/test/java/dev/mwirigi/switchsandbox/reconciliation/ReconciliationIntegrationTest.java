package dev.mwirigi.switchsandbox.reconciliation;

import dev.mwirigi.switchsandbox.PostgresTestBase;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReconciliationIntegrationTest extends PostgresTestBase {

    @Autowired
    private PaymentTransitionService transitionService;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void classifiesAllFiveDiscrepanciesDeduplicatesBatchAndBlocksPathTraversal() throws Exception {
        String merchantKey = "sk_test_recon_m_" + UUID.randomUUID();
        String operatorKey = createOperatorKey("sk_test_recon_op_" + UUID.randomUUID());
        createFundedMerchant("RECON", merchantKey, CurrencyCode.KES, 1_000_000L);
        createFundedMerchant("RECON-EUR", merchantKey + "-unused", CurrencyCode.EUR, 100_000L);

        // Use an isolated synthetic settlement date so unrelated tests do not pollute the query window
        LocalDate settlementDate = LocalDate.of(2026, 6, 15);
        Timestamp pinnedTs = Timestamp.from(settlementDate.atTime(10, 0).toInstant(ZoneOffset.UTC));

        UUID tExact = createSettledTransferOnDate(merchantKey, "idem-rec-exact", 10_000L, "KES", pinnedTs);
        UUID tMissing = createSettledTransferOnDate(merchantKey, "idem-rec-miss", 20_000L, "KES", pinnedTs);
        UUID tAmount = createSettledTransferOnDate(merchantKey, "idem-rec-amt", 30_000L, "KES", pinnedTs);
        UUID tCurrency = createSettledTransferOnDate(merchantKey, "idem-rec-cur", 40_000L, "KES", pinnedTs);
        UUID tStatus = createForwardedTransferOnDate(merchantKey, "idem-rec-stat", 50_000L, "KES", pinnedTs);
        UUID tOrphan = UUID.randomUUID();

        String csv = String.join("\n",
                "transfer_id,acquirer_reference,amount_minor,currency,external_status",
                tExact + ",ACQ-EXACT,10000,KES,SETTLED",
                tAmount + ",ACQ-AMT,30500,KES,SETTLED",
                tCurrency + ",ACQ-CUR,40000,USD,SETTLED",
                tStatus + ",ACQ-STAT,50000,KES,SETTLED",
                tOrphan + ",ACQ-ORPHAN,99000,KES,SETTLED"
        );

        String fileName = "eod-clearing-2026-06-15.csv";
        Path dropFile = TEST_DROP_DIR.resolve(fileName);
        Files.writeString(dropFile, csv, StandardCharsets.UTF_8);

        // 1. Trigger from drop directory -> 201 Created, 1 match + 5 discrepancies
        ResponseEntity<String> firstRun = http.post()
                .uri("/v1/admin/reconciliation/batches")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("fileName", fileName, "settlementDate", settlementDate.toString()))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));

        assertThat(firstRun.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode batch = mapper.readTree(firstRun.getBody());
        assertThat(batch.get("status").asString()).isEqualTo("RECONCILED_WITH_DISCREPANCIES");
        assertThat(batch.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(batch.get("discrepancyCount").asInt()).isEqualTo(5);
        assertThat(batch.get("duplicateBatch").asBoolean()).isFalse();

        List<String> types = new ArrayList<>();
        batch.get("discrepancies").forEach(d -> types.add(d.get("type").asString()));
        assertThat(types).containsExactlyInAnyOrder(
                "MISSING_DOWNSTREAM",
                "ORPHAN_DOWNSTREAM",
                "AMOUNT_MISMATCH",
                "CURRENCY_MISMATCH",
                "STATUS_MISMATCH"
        );
        String batchId = batch.get("batchId").asString();

        // 2. Re-trigger identical file -> 200 OK idempotent replay with same batchId
        ResponseEntity<String> dupRun = http.post()
                .uri("/v1/admin/reconciliation/batches")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("fileName", fileName, "settlementDate", settlementDate.toString()))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(dupRun.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode dupJson = mapper.readTree(dupRun.getBody());
        assertThat(dupJson.get("batchId").asString()).isEqualTo(batchId);
        assertThat(dupJson.get("duplicateBatch").asBoolean()).isTrue();

        // 3. GET batch by ID returns persisted summary
        ResponseEntity<String> fetched = http.get()
                .uri("/v1/admin/reconciliation/batches/" + batchId)
                .header("X-API-Key", operatorKey)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(fetched.getBody()).get("discrepancyCount").asInt()).isEqualTo(5);

        // 4. Path traversal rejected -> 422 INVALID_CLEARING_FILE
        ResponseEntity<String> traversal = http.post()
                .uri("/v1/admin/reconciliation/batches")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("fileName", "../etc/passwd", "settlementDate", settlementDate.toString()))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(traversal.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(mapper.readTree(traversal.getBody()).get("reason_code").asString()).isEqualTo("INVALID_CLEARING_FILE");

        // 5. Merchant actor rejected -> 403 INSUFFICIENT_ROLE
        ResponseEntity<String> merchForbidden = http.get()
                .uri("/v1/admin/reconciliation/batches/" + batchId)
                .header("X-API-Key", merchantKey)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(merchForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Verify tMissing was specifically flagged
        assertThat(batch.toString()).contains(tMissing.toString());
    }

    private UUID createForwardedTransferOnDate(
            String merchantKey, String idemKey, long amount, String currency, Timestamp createdAt
    ) throws Exception {
        ResponseEntity<String> created = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", merchantKey)
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", amount,
                        "currency", currency,
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-6666",
                        "reference", "REF-" + idemKey
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        UUID id = UUID.fromString(mapper.readTree(created.getBody()).get("transferId").asString());
        transitionService.markForwarded(id, "ACQ-" + idemKey);
        jdbc.sql("UPDATE payment_transfers SET created_at = :ts WHERE id = :id")
                .param("ts", createdAt)
                .param("id", id)
                .update();
        return id;
    }

    private UUID createSettledTransferOnDate(
            String merchantKey, String idemKey, long amount, String currency, Timestamp createdAt
    ) throws Exception {
        UUID id = createForwardedTransferOnDate(merchantKey, idemKey, amount, currency, createdAt);
        transitionService.settleTransfer(id, "ACQ-SET-" + idemKey);
        return id;
    }
}
