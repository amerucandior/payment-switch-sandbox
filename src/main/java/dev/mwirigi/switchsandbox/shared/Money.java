package dev.mwirigi.switchsandbox.shared;

import java.util.Objects;

/**
 * Immutable positive integer minor-unit monetary value (BR-01).
 * Zero floating-point arithmetic is permitted anywhere in the switch.
 */
public record Money(long amountMinor, CurrencyCode currency) {

    public Money {
        if (amountMinor <= 0) {
            throw DomainException.badRequest(
                    ReasonCode.VALIDATION_ERROR,
                    "Monetary amountMinor must be strictly positive (> 0)."
            );
        }
        Objects.requireNonNull(currency, "currency must not be null");
    }

    public static Money of(long amountMinor, String currencyCode) {
        return new Money(amountMinor, CurrencyCode.parseStrict(currencyCode));
    }
}
