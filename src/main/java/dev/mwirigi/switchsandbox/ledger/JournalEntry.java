package dev.mwirigi.switchsandbox.ledger;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure domain aggregate enforcing double-entry balance and single-currency invariants (BR-02).
 */
public record JournalEntry(
        UUID id,
        UUID transferId,
        JournalEntryType entryType,
        CurrencyCode currency,
        String description,
        List<LedgerPosting> postings
) {

    public JournalEntry {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(entryType, "entryType must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        if (description == null || description.isBlank()) {
            throw DomainException.badRequest(ReasonCode.VALIDATION_ERROR, "Journal description is required.");
        }
        if (postings == null || postings.size() < 2) {
            throw DomainException.unprocessable(
                    ReasonCode.UNBALANCED_JOURNAL_ENTRY,
                    "A journal entry must contain at least two ledger postings."
            );
        }

        long debitSum = 0L;
        long creditSum = 0L;
        for (LedgerPosting posting : postings) {
            Objects.requireNonNull(posting, "posting must not be null");
            if (posting.currency() != currency) {
                throw DomainException.unprocessable(
                        ReasonCode.MIXED_CURRENCY_JOURNAL_ENTRY,
                        "All postings in a journal entry must share currency " + currency + "."
                );
            }
            if (posting.direction() == PostingDirection.DEBIT) {
                debitSum = Math.addExact(debitSum, posting.amountMinor());
            } else {
                creditSum = Math.addExact(creditSum, posting.amountMinor());
            }
        }
        if (debitSum != creditSum) {
            throw DomainException.unprocessable(
                    ReasonCode.UNBALANCED_JOURNAL_ENTRY,
                    "Journal entry is unbalanced: debits=" + debitSum + ", credits=" + creditSum + "."
            );
        }
        postings = List.copyOf(postings);
    }
}
