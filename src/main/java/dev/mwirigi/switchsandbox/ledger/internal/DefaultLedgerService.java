package dev.mwirigi.switchsandbox.ledger.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.ledger.JournalEntry;
import dev.mwirigi.switchsandbox.ledger.JournalEntryType;
import dev.mwirigi.switchsandbox.ledger.LedgerAccountType;
import dev.mwirigi.switchsandbox.ledger.LedgerPosting;
import dev.mwirigi.switchsandbox.ledger.LedgerService;
import dev.mwirigi.switchsandbox.ledger.PostingDirection;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
class DefaultLedgerService implements LedgerService {

    private final JdbcLedgerRepository repository;

    DefaultLedgerService(JdbcLedgerRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional
    public UUID postFunding(UUID merchantId, Money money, String description) {
        UUID contraId = repository.findSystemAccountId(LedgerAccountType.SYSTEM_FUNDING_CONTRA, money.currency());
        UUID operatingId = repository.findMerchantOperatingAccountId(merchantId, money.currency());

        JournalEntry entry = new JournalEntry(
                UuidCreator.getTimeOrderedEpoch(),
                null,
                JournalEntryType.FUNDING,
                money.currency(),
                description,
                List.of(
                        new LedgerPosting(contraId, money.currency(), PostingDirection.DEBIT, money.amountMinor()),
                        new LedgerPosting(operatingId, money.currency(), PostingDirection.CREDIT, money.amountMinor())
                )
        );
        return repository.postBalancedEntry(entry);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postReserve(UUID merchantId, UUID transferId, Money money) {
        UUID operatingId = repository.findMerchantOperatingAccountId(merchantId, money.currency());
        UUID suspenseId = repository.findSystemAccountId(LedgerAccountType.CLEARING_SUSPENSE, money.currency());

        JournalEntry entry = new JournalEntry(
                UuidCreator.getTimeOrderedEpoch(),
                transferId,
                JournalEntryType.RESERVE,
                money.currency(),
                "Reserve funds for transfer " + transferId,
                List.of(
                        new LedgerPosting(operatingId, money.currency(), PostingDirection.DEBIT, money.amountMinor()),
                        new LedgerPosting(suspenseId, money.currency(), PostingDirection.CREDIT, money.amountMinor())
                )
        );
        return repository.postBalancedEntry(entry);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postSettlement(UUID transferId, Money money) {
        UUID suspenseId = repository.findSystemAccountId(LedgerAccountType.CLEARING_SUSPENSE, money.currency());
        UUID settlementId = repository.findSystemAccountId(LedgerAccountType.SETTLEMENT_CONTROL, money.currency());

        JournalEntry entry = new JournalEntry(
                UuidCreator.getTimeOrderedEpoch(),
                transferId,
                JournalEntryType.SETTLEMENT,
                money.currency(),
                "Settle clearing for transfer " + transferId,
                List.of(
                        new LedgerPosting(suspenseId, money.currency(), PostingDirection.DEBIT, money.amountMinor()),
                        new LedgerPosting(settlementId, money.currency(), PostingDirection.CREDIT, money.amountMinor())
                )
        );
        return repository.postBalancedEntry(entry);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postReversal(UUID merchantId, UUID transferId, Money money, String reason) {
        UUID suspenseId = repository.findSystemAccountId(LedgerAccountType.CLEARING_SUSPENSE, money.currency());
        UUID operatingId = repository.findMerchantOperatingAccountId(merchantId, money.currency());

        JournalEntry entry = new JournalEntry(
                UuidCreator.getTimeOrderedEpoch(),
                transferId,
                JournalEntryType.REVERSAL,
                money.currency(),
                "Compensating reversal for transfer " + transferId + ": " + reason,
                List.of(
                        new LedgerPosting(suspenseId, money.currency(), PostingDirection.DEBIT, money.amountMinor()),
                        new LedgerPosting(operatingId, money.currency(), PostingDirection.CREDIT, money.amountMinor())
                )
        );
        return repository.postBalancedEntry(entry);
    }

    @Override
    @Transactional(readOnly = true)
    public long getMerchantAvailableBalance(UUID merchantId, CurrencyCode currency) {
        UUID operatingId = repository.findMerchantOperatingAccountId(merchantId, currency);
        return repository.queryAvailableBalance(operatingId);
    }

    @Override
    @Transactional(readOnly = true)
    public long getSystemAccountBalance(LedgerAccountType systemType, CurrencyCode currency) {
        UUID systemId = repository.findSystemAccountId(systemType, currency);
        return repository.queryAvailableBalance(systemId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean verifyAllJournalsBalanced() {
        return repository.countUnbalancedJournals() == 0L;
    }
}
