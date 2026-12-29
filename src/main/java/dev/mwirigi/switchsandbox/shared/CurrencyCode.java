package dev.mwirigi.switchsandbox.shared;

import java.util.Locale;

/**
 * ISO 4217 allowlist for Slice 1 single-currency integer minor-unit transfers (BR-01).
 */
public enum CurrencyCode {
    KES,
    USD,
    EUR;

    public static CurrencyCode parseStrict(String raw) {
        if (raw == null || raw.isBlank()) {
            throw DomainException.unprocessable(
                    ReasonCode.UNSUPPORTED_CURRENCY,
                    "Currency code is required and must be one of KES, USD, EUR."
            );
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (CurrencyCode candidate : values()) {
            if (candidate.name().equals(normalized)) {
                return candidate;
            }
        }
        throw DomainException.unprocessable(
                ReasonCode.UNSUPPORTED_CURRENCY,
                "Unsupported currency '" + normalized + "'. Allowed currencies: KES, USD, EUR."
        );
    }
}
