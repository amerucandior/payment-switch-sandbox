package dev.mwirigi.switchsandbox.ledger;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;

import java.util.Objects;
import java.util.UUID;

/**
 * Single immutable debit or credit leg of a balanced JournalEntry (BR-01, BR-02).
 */
public record LedgerPosting(
        UUID ledgerAccountId,
        CurrencyCode currency,
        PostingDirection direction,
        long amountMinor
) {

    public LedgerPosting {
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        if (amountMinor <= 0) {
            throw DomainException.badRequest(
                    ReasonCode.VALIDATION_ERROR,
                    "Ledger posting amountMinor must be strictly positive."
            );
        }
    }
}
