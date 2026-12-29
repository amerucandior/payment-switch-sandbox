package dev.mwirigi.switchsandbox;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AC-15 Observability & Actuator Hardening Verification:
 * Verifies X-Request-ID echo, W3C traceparent handling, liveness/readiness probes,
 * Prometheus RED + HikariCP + domain SAF/payment metrics, and unexposed sensitive Actuator routes.
 */
class ObservabilityContractIntegrationTest extends PostgresTestBase {

    @Test
    void exposesHealthPrometheusDomainMetricsAndBlocksSensitiveActuatorRoutes() {
        String merchantKey = "sk_test_obs_" + UUID.randomUUID();
        createFundedMerchant("OBS", merchantKey, CurrencyCode.KES, 100_000L);

        ResponseEntity<String> submitRes = http.post()
                .uri("/v1/payments")
                .header("X-API-Key", merchantKey)
                .header("Idempotency-Key", "idem-obs-01")
                .header("X-Request-ID", "req-obs-verify-01")
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "amountMinor", 5_000L,
                        "currency", "KES",
                        "beneficiaryCode", "SYNTH-BANK-OBS",
                        "beneficiaryAccount", "SYNTH-ACCT-3333",
                        "reference", "REF-OBS-01"
                ))
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .headers(r.getHeaders())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(submitRes.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(submitRes.getHeaders().getFirst("X-Request-ID")).isEqualTo("req-obs-verify-01");

        // Health probes
        assertThat(getStatus("/actuator/health/liveness")).isEqualTo(HttpStatus.OK);
        assertThat(getStatus("/actuator/health/readiness")).isEqualTo(HttpStatus.OK);

        // Prometheus scrape endpoint contains RED, HikariCP, and Switch domain metrics
        ResponseEntity<String> prom = http.get()
                .uri("/actuator/prometheus")
                .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                        .body(new String(r.getBody().readAllBytes())));
        assertThat(prom.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prom.getBody())
                .contains("http_server_requests_seconds")
                .contains("hikaricp_connections")
                .contains("switch_payments_submitted_total")
                .contains("switch_saf_outbox_depth")
                .contains("switch_saf_dlq_total");

        // Sensitive Actuator endpoints must NOT be exposed (OWASP API8/API9)
        assertThat(getStatus("/actuator/env")).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(getStatus("/actuator/heapdump")).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(getStatus("/actuator/mappings")).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private HttpStatus getStatus(String uri) {
        return http.get()
                .uri(uri)
                .exchange((req, r) -> HttpStatus.valueOf(r.getStatusCode().value()));
    }
}
