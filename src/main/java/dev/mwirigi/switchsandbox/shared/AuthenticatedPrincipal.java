package dev.mwirigi.switchsandbox.shared;

import java.util.Objects;
import java.util.UUID;

/**
 * Server-resolved authenticated actor derived strictly from SHA-256 hashed X-API-Key lookup.
 */
public record AuthenticatedPrincipal(UUID apiKeyId, UUID merchantId, ActorRole role) {

    public AuthenticatedPrincipal {
        Objects.requireNonNull(apiKeyId, "apiKeyId must not be null");
        Objects.requireNonNull(role, "role must not be null");
        if (role == ActorRole.MERCHANT && merchantId == null) {
            throw new IllegalArgumentException("MERCHANT principal must carry merchantId");
        }
        if (role == ActorRole.OPERATOR && merchantId != null) {
            throw new IllegalArgumentException("OPERATOR principal must not carry merchantId");
        }
    }

    public UUID requireMerchantId() {
        if (role != ActorRole.MERCHANT || merchantId == null) {
            throw DomainException.forbidden("This operation requires the MERCHANT role.");
        }
        return merchantId;
    }

    public void requireOperator() {
        if (role != ActorRole.OPERATOR) {
            throw DomainException.forbidden("This operation requires the OPERATOR role.");
        }
    }
}
