package dev.mwirigi.switchsandbox.saf.internal;

import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;

/**
 * Outbound HTTP adapter to the WireMock Synthetic Acquirer with mandatory connect/read timeouts (TB-4).
 * Always executes strictly outside any @Transactional database boundary.
 */
@Component
class WireMockAcquirerAdapter implements AcquirerGateway {

    private static final Logger log = LoggerFactory.getLogger(WireMockAcquirerAdapter.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    WireMockAcquirerAdapter(SwitchProperties properties, ObjectMapper objectMapper) {
        HttpClient jdkClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.acquirer().connectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(jdkClient);
        requestFactory.setReadTimeout(Duration.ofMillis(properties.acquirer().readTimeoutMs()));

        this.restClient = RestClient.builder()
                .baseUrl(properties.acquirer().baseUrl())
                .requestFactory(requestFactory)
                .build();
        this.objectMapper = objectMapper;
    }

    @Override
    public DispatchOutcome dispatch(UUID transferId, String payloadJson) {
        try {
            return restClient.post()
                    .uri("/acquirer/transfers")
                    .header("X-Switch-Transfer-Id", transferId.toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payloadJson)
                    .exchange((req, res) -> {
                        int status = res.getStatusCode().value();
                        String rawBody = new String(res.getBody().readAllBytes());
                        if (status >= 200 && status < 300) {
                            String acquirerRef = extractAcquirerRef(rawBody, transferId);
                            return new Acknowledged(acquirerRef);
                        }
                        if (status == 429 || status >= 500) {
                            return new TransientFailure("ACQUIRER_HTTP_" + status,
                                    "Transient downstream failure HTTP " + status);
                        }
                        if (status >= 400 && status < 500) {
                            return new PermanentRejection("ACQUIRER_REJECT_" + status,
                                    "Permanent acquirer rejection HTTP " + status);
                        }
                        return new TransientFailure("ACQUIRER_UNEXPECTED_" + status,
                                "Unexpected acquirer response HTTP " + status);
                    });
        } catch (RestClientException ex) {
            log.warn("Transient acquirer I/O error transferId={} message={}", transferId, ex.getMessage());
            return new TransientFailure("ACQUIRER_IO_TIMEOUT", "Acquirer network/timeout error");
        }
    }

    private String extractAcquirerRef(String rawBody, UUID transferId) {
        if (rawBody != null && !rawBody.isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(rawBody);
                JsonNode ref = node.get("acquirerReference");
                if (ref != null && !ref.isNull() && !ref.asString().isBlank()) {
                    return ref.asString();
                }
            } catch (Exception ignored) {
                // Fall back to deterministic synthetic reference if body is non-JSON
            }
        }
        return "ACQ-ACK-" + transferId.toString().substring(0, 8);
    }
}
