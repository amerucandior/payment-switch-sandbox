package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentQuerySecurityIntegrationTest extends PostgresTestBase {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void enforcesMerchantOwnershipMaskingAndRoleBoundaries() throws Exception {
        String keyA = "sk_test_sec_a_" + UUID.randomUUID();
        String keyB = "sk_test_sec_b_" + UUID.randomUUID();
        String operatorKey = createOperatorKey("sk_test_op_" + UUID.randomUUID());

        createFundedMerchant("SEC-A", keyA, CurrencyCode.KES, 200_000L);
        createFundedMerchant("SEC-B", keyB, CurrencyCode.KES, 200_000L);

        ResponseEntity<String> created = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", keyA)
                .header("Idempotency-Key", "idem-sec-01")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", 25_000L,
                        "currency", "KES",
                        "beneficiaryCode", "SYNTH-BANK-01",
                        "beneficiaryAccount", "SYNTH-ACCT-7777",
                        "reference", "REF-SEC-01"
                ))
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .body(new String(res.getBody().readAllBytes())));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        String transferId = mapper.readTree(created.getBody()).get("transferId").asString();

        // Owner queries own transfer -> 200 OK
        ResponseEntity<String> ownGet = get("/v1/payments/" + transferId, keyA);
        assertThat(ownGet.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(ownGet.getBody()).get("transferId").asString()).isEqualTo(transferId);

        // Different merchant -> 404 TRANSFER_NOT_FOUND (no IDOR existence leak)
        ResponseEntity<String> foreignGet = get("/v1/payments/" + transferId, keyB);
        assertThat(foreignGet.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mapper.readTree(foreignGet.getBody()).get("reason_code").asString()).isEqualTo("TRANSFER_NOT_FOUND");

        // Missing API key -> 401 AUTHENTICATION_REQUIRED
        ResponseEntity<String> unauth = http.get()
                .uri("/v1/payments/" + transferId)
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .body(new String(res.getBody().readAllBytes())));
        assertThat(unauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(mapper.readTree(unauth.getBody()).get("reason_code").asString()).isEqualTo("AUTHENTICATION_REQUIRED");

        // Operator calling merchant payment endpoint -> 403 INSUFFICIENT_ROLE
        ResponseEntity<String> opOnMerchant = get("/v1/payments/" + transferId, operatorKey);
        assertThat(opOnMerchant.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(mapper.readTree(opOnMerchant.getBody()).get("reason_code").asString()).isEqualTo("INSUFFICIENT_ROLE");

        // Merchant calling operator admin endpoint -> 403 INSUFFICIENT_ROLE
        ResponseEntity<String> merchOnAdmin = http.post()
                .uri("/v1/admin/transfers/" + transferId + "/resolve")
                .header("X-API-Key", keyA)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("resolution", "REVERSE", "operatorReason", "Attempted privilege escalation"))
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .body(new String(res.getBody().readAllBytes())));
        assertThat(merchOnAdmin.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(mapper.readTree(merchOnAdmin.getBody()).get("reason_code").asString()).isEqualTo("INSUFFICIENT_ROLE");
    }

    private ResponseEntity<String> get(String uri, String apiKey) {
        return http.get()
                .uri(uri)
                .header("X-API-Key", apiKey)
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .body(new String(res.getBody().readAllBytes())));
    }
}
