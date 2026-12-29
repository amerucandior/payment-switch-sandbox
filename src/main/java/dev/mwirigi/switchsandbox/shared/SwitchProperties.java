package dev.mwirigi.switchsandbox.shared;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * Fail-fast validated configuration properties for Payment Switch Sandbox (NFR-06).
 */
@Validated
@ConfigurationProperties(prefix = "switch")
public record SwitchProperties(
        @Valid @NotNull Saf saf,
        @Valid @NotNull Acquirer acquirer,
        @Valid @NotNull Callback callback,
        @Valid @NotNull Reconciliation reconciliation,
        @Valid @NotNull Seed seed
) {

    public enum MtlsMode {
        DIRECT_TLS,
        PROXY_HEADER,
        DUAL
    }

    public record Saf(
            boolean enabled,
            @Min(25) @Max(60000) long pollIntervalMs,
            @Min(1) @Max(200) int batchSize,
            @Min(1) @Max(10) int maxAttempts,
            @Min(10) @Max(60000) long baseBackoffMs,
            @Min(50) @Max(300000) long maxBackoffMs,
            @Min(5) @Max(300) int leaseSeconds
    ) {
    }

    public record Acquirer(
            @NotBlank String baseUrl,
            @Min(100) @Max(30000) int connectTimeoutMs,
            @Min(100) @Max(60000) int readTimeoutMs
    ) {
    }

    public record Callback(
            @NotBlank @Size(min = 32) String hmacSecret,
            @Min(30) @Max(3600) long replayWindowSeconds,
            @NotNull MtlsMode mtlsMode,
            @NotNull List<String> allowedCertFingerprints,
            @NotNull List<String> allowedCertSubjects
    ) {
        public Callback {
            boolean hasFingerprint = allowedCertFingerprints != null
                    && allowedCertFingerprints.stream().anyMatch(s -> s != null && !s.isBlank());
            boolean hasSubject = allowedCertSubjects != null
                    && allowedCertSubjects.stream().anyMatch(s -> s != null && !s.isBlank());
            if (!hasFingerprint && !hasSubject) {
                throw new IllegalArgumentException(
                        "Fail-closed mTLS config: at least one allowedCertFingerprints or allowedCertSubjects must be set."
                );
            }
        }
    }

    public record Reconciliation(
            @NotBlank String dropDir,
            @Min(1024) @Max(52428800) long maxFileBytes
    ) {
    }

    public record Seed(boolean enabled) {
    }
}
