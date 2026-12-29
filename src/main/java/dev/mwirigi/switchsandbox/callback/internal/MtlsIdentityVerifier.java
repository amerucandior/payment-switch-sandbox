package dev.mwirigi.switchsandbox.callback.internal;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Dual-mode synthetic mTLS identity verifier (ADR-003, TB-3).
 * Supports both live TLS peer X.509 certificates (mtls profile) and allowlisted proxy headers.
 */
@Component
class MtlsIdentityVerifier {

    public static final String X509_ATTR = "jakarta.servlet.request.X509Certificate";
    public static final String HEADER_FINGERPRINT = "X-Client-Cert-Fingerprint";
    public static final String HEADER_SUBJECT = "X-Client-Cert-Subject";

    private final SwitchProperties.MtlsMode mode;
    private final Set<String> allowedFingerprints;
    private final Set<String> allowedSubjects;

    MtlsIdentityVerifier(SwitchProperties properties) {
        this.mode = properties.callback().mtlsMode();
        this.allowedFingerprints = properties.callback().allowedCertFingerprints().stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.allowedSubjects = properties.callback().allowedCertSubjects().stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .collect(Collectors.toUnmodifiableSet());
    }

    String verifyAndExtractIdentity(HttpServletRequest request) {
        Object attr = request.getAttribute(X509_ATTR);
        if (attr instanceof X509Certificate[] certs && certs.length > 0 && certs[0] != null) {
            return verifyPeerCertificate(certs[0]);
        }

        if (mode == SwitchProperties.MtlsMode.DIRECT_TLS) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_MTLS_INVALID,
                    "Direct TLS client certificate is required on callback endpoint."
            );
        }

        String headerFp = request.getHeader(HEADER_FINGERPRINT);
        String headerSubj = request.getHeader(HEADER_SUBJECT);
        boolean hasFp = headerFp != null && !headerFp.isBlank();
        boolean hasSubj = headerSubj != null && !headerSubj.isBlank();
        if (!hasFp && !hasSubj) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_MTLS_INVALID,
                    "Missing synthetic mTLS client certificate identity."
            );
        }

        if (hasFp && !allowedFingerprints.contains(headerFp.trim().toUpperCase(Locale.ROOT))) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_MTLS_INVALID,
                    "Client certificate fingerprint is not allowlisted."
            );
        }
        if (hasSubj && !allowedSubjects.contains(headerSubj.trim())) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_MTLS_INVALID,
                    "Client certificate subject is not allowlisted."
            );
        }
        return hasSubj ? "proxy:" + headerSubj.trim() : "proxy:" + headerFp.trim();
    }

    private String verifyPeerCertificate(X509Certificate cert) {
        String subject = cert.getSubjectX500Principal().getName();
        String fingerprint;
        try {
            fingerprint = "SHA256:" + Sha256Util.sha256Hex(cert.getEncoded()).toUpperCase(Locale.ROOT);
        } catch (CertificateEncodingException e) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_MTLS_INVALID,
                    "Unable to encode peer X.509 client certificate."
            );
        }

        boolean fpOk = allowedFingerprints.contains(fingerprint);
        boolean subjOk = allowedSubjects.contains(subject);
        if (!fpOk && !subjOk) {
            throw DomainException.unauthorized(
                    ReasonCode.CALLBACK_MTLS_INVALID,
                    "Peer X.509 client certificate is not allowlisted."
            );
        }
        return "tls:" + subject;
    }
}
