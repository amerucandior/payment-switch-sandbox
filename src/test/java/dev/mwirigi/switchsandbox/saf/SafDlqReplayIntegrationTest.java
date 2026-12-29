package dev.mwirigi.switchsandbox.saf;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

class SafDlqReplayIntegrationTest extends PostgresTestBase {

    @Autowired
    private SafDlqService safDlqService;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void isolateSafQueue() {
        jdbc.sql("UPDATE saf_outbox_messages SET status = 'DELIVERED' WHERE status IN ('PENDING', 'RETRY_SCHEDULED', 'IN_PROGRESS')")
                .update();
    }

    @Test
    void operatorReplaysSuspenseHoldMessageAndBlocksMerchantOrFinalizedTransfer() throws Exception {
        String merchantKey = "sk_test_replay_m_" + UUID.randomUUID();
        String operatorKey = createOperatorKey("sk_test_replay_op_" + UUID.randomUUID());
        createFundedMerchant("REPLAY-M", merchantKey, CurrencyCode.KES, 300_000L);

        ResponseEntity<String> created = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", merchantKey)
                .header("Idempotency-Key", "idem-replay-01")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", 50_000L,
                        "currency", "KES",
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-5555",
                        "reference", "REF-REPLAY-01"
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        UUID transferId = UUID.fromString(mapper.readTree(created.getBody()).get("transferId").asString());

        // Exhaust retries -> DEAD_LETTERED + SUSPENSE_HOLD
        WIREMOCK.stubFor(post(urlEqualTo("/acquirer/transfers")).willReturn(aResponse().withStatus(503)));
        for (int i = 0; i < 5; i++) {
            jdbc.sql("UPDATE saf_outbox_messages SET next_attempt_at = NOW() - INTERVAL '1 second' WHERE transfer_id = :id")
                    .param("id", transferId).update();
            safDlqService.processDueMessagesOnce();
        }

        UUID messageId = jdbc.sql("SELECT id FROM saf_outbox_messages WHERE transfer_id = :id")
                .param("id", transferId).query(UUID.class).single();

        // Merchant cannot list or replay DLQ -> 403 INSUFFICIENT_ROLE
        ResponseEntity<String> merchList = http.get()
                .uri("/v1/admin/saf/dlq")
                .header("X-API-Key", merchantKey)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(merchList.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Operator lists DLQ -> finds messageId
        ResponseEntity<String> opList = http.get()
                .uri("/v1/admin/saf/dlq?limit=50&offset=0")
                .header("X-API-Key", operatorKey)
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(opList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(opList.getBody()).contains(messageId.toString());

        // Operator replays message -> 202 Accepted, replayCount = 1, status = PENDING
        ResponseEntity<String> replayRes = http.post()
                .uri("/v1/admin/saf/dlq/" + messageId + "/replay")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("operatorReason", "Acquirer maintenance window complete; safe to replay"))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(replayRes.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode replayJson = mapper.readTree(replayRes.getBody());
        assertThat(replayJson.get("status").asString()).isEqualTo("PENDING");
        assertThat(replayJson.get("replayCount").asInt()).isEqualTo(1);

        // Now force back to DEAD_LETTERED, then operator settles SUSPENSE_HOLD -> replay must be rejected 409 TRANSFER_ALREADY_FINALIZED
        jdbc.sql("UPDATE saf_outbox_messages SET status = 'DEAD_LETTERED' WHERE id = :id")
                .param("id", messageId).update();

        ResponseEntity<String> resolveRes = http.post()
                .uri("/v1/admin/transfers/" + transferId + "/resolve")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "resolution", "SETTLE",
                        "operatorReason", "Confirmed settled in acquirer EOD report",
                        "externalReference", "ACQ-EOD-CONFIRMED-01"
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(resolveRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(resolveRes.getBody()).get("status").asString()).isEqualTo("SETTLED");

        ResponseEntity<String> replayAfterSettle = http.post()
                .uri("/v1/admin/saf/dlq/" + messageId + "/replay")
                .header("X-API-Key", operatorKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("operatorReason", "Should fail because transfer is finalized"))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(replayAfterSettle.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mapper.readTree(replayAfterSettle.getBody()).get("reason_code").asString())
                .isEqualTo("TRANSFER_ALREADY_FINALIZED");
    }
}
