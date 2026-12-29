package dev.mwirigi.switchsandbox.ledger;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JournalEntryTest {

    @Test
    void acceptsBalancedSingleCurrencyJournalEntry() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        JournalEntry entry = new JournalEntry(
                UUID.randomUUID(),
                UUID.randomUUID(),
                JournalEntryType.RESERVE,
                CurrencyCode.KES,
                "Balanced reserve",
                List.of(
                        new LedgerPosting(a1, CurrencyCode.KES, PostingDirection.DEBIT, 125_000L),
                        new LedgerPosting(a2, CurrencyCode.KES, PostingDirection.CREDIT, 125_000L)
                )
        );
        assertThat(entry.postings()).hasSize(2);
    }

    @Test
    void rejectsUnbalancedPostings() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        assertThatThrownBy(() -> new JournalEntry(
                UUID.randomUUID(),
                UUID.randomUUID(),
                JournalEntryType.RESERVE,
                CurrencyCode.USD,
                "Unbalanced",
                List.of(
                        new LedgerPosting(a1, CurrencyCode.USD, PostingDirection.DEBIT, 1000L),
                        new LedgerPosting(a2, CurrencyCode.USD, PostingDirection.CREDIT, 999L)
                )
        ))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.UNBALANCED_JOURNAL_ENTRY);
    }

    @Test
    void rejectsMixedCurrencyPostings() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        assertThatThrownBy(() -> new JournalEntry(
                UUID.randomUUID(),
                UUID.randomUUID(),
                JournalEntryType.RESERVE,
                CurrencyCode.KES,
                "Mixed currency",
                List.of(
                        new LedgerPosting(a1, CurrencyCode.KES, PostingDirection.DEBIT, 1000L),
                        new LedgerPosting(a2, CurrencyCode.USD, PostingDirection.CREDIT, 1000L)
                )
        ))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.MIXED_CURRENCY_JOURNAL_ENTRY);
    }

    @Test
    void rejectsSingleLegPosting() {
        assertThatThrownBy(() -> new JournalEntry(
                UUID.randomUUID(),
                null,
                JournalEntryType.FUNDING,
                CurrencyCode.EUR,
                "Single leg",
                List.of(new LedgerPosting(UUID.randomUUID(), CurrencyCode.EUR, PostingDirection.CREDIT, 500L))
        ))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.UNBALANCED_JOURNAL_ENTRY);
    }
}
