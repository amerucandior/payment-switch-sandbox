package dev.mwirigi.switchsandbox.ledger.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.ledger.JournalEntry;
import dev.mwirigi.switchsandbox.ledger.LedgerAccountType;
import dev.mwirigi.switchsandbox.ledger.LedgerPosting;
import dev.mwirigi.switchsandbox.ledger.PostingDirection;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
class JdbcLedgerRepository {

    private final JdbcClient jdbc;

    record LockedAccount(UUID id, CurrencyCode currency, long availableBalanceMinor, boolean allowNegative) {
    }

    JdbcLedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    UUID findMerchantOperatingAccountId(UUID merchantId, CurrencyCode currency) {
        return jdbc.sql("""
                SELECT id FROM ledger_accounts
                WHERE merchant_id = :merchantId
                  AND account_type = 'MERCHANT_OPERATING'
                  AND currency = :currency
                """)
                .param("merchantId", merchantId)
                .param("currency", currency.name())
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> DomainException.unprocessable(
                        ReasonCode.INSUFFICIENT_FUNDS,
                        "No operating ledger account exists for merchant in currency " + currency + "."
                ));
    }

    UUID findSystemAccountId(LedgerAccountType accountType, CurrencyCode currency) {
        if (accountType == LedgerAccountType.MERCHANT_OPERATING) {
            throw new IllegalArgumentException("MERCHANT_OPERATING is not a system account");
        }
        return jdbc.sql("""
                SELECT id FROM ledger_accounts
                WHERE merchant_id IS NULL
                  AND account_type = :type
                  AND currency = :currency
                """)
                .param("type", accountType.name())
                .param("currency", currency.name())
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException(
                        "System ledger account missing for type=" + accountType + ", currency=" + currency
                ));
    }

    /**
     * Locks all target accounts in deterministic ascending UUID order (FOR UPDATE),
     * validates non-negative balance invariants (BR-04), inserts append-only journal & postings (BR-03),
     * and updates cached available_balance_minor atomically within the caller's transaction.
     */
    UUID postBalancedEntry(JournalEntry entry) {
        List<UUID> sortedAccountIds = entry.postings().stream()
                .map(LedgerPosting::ledgerAccountId)
                .distinct()
                .sorted()
                .toList();

        List<LockedAccount> lockedAccounts = jdbc.sql("""
                SELECT id, currency, available_balance_minor, allow_negative
                FROM ledger_accounts
                WHERE id IN (:ids)
                ORDER BY id ASC
                FOR UPDATE
                """)
                .param("ids", sortedAccountIds)
                .query((rs, rowNum) -> new LockedAccount(
                        rs.getObject("id", UUID.class),
                        CurrencyCode.valueOf(rs.getString("currency").trim()),
                        rs.getLong("available_balance_minor"),
                        rs.getBoolean("allow_negative")
                ))
                .list();

        if (lockedAccounts.size() != sortedAccountIds.size()) {
            throw new IllegalStateException("One or more target ledger accounts could not be locked.");
        }

        Map<UUID, LockedAccount> byId = new HashMap<>();
        for (LockedAccount acc : lockedAccounts) {
            if (acc.currency() != entry.currency()) {
                throw DomainException.unprocessable(
                        ReasonCode.MIXED_CURRENCY_JOURNAL_ENTRY,
                        "Ledger account currency mismatch for account " + acc.id() + "."
                );
            }
            byId.put(acc.id(), acc);
        }

        Map<UUID, Long> deltas = new HashMap<>();
        for (LedgerPosting posting : entry.postings()) {
            long signed = posting.direction() == PostingDirection.CREDIT
                    ? posting.amountMinor()
                    : -posting.amountMinor();
            deltas.merge(posting.ledgerAccountId(), signed, Math::addExact);
        }

        Map<UUID, Long> newBalances = new HashMap<>();
        for (Map.Entry<UUID, Long> delta : deltas.entrySet()) {
            LockedAccount acc = byId.get(delta.getKey());
            long updated = Math.addExact(acc.availableBalanceMinor(), delta.getValue());
            if (!acc.allowNegative() && updated < 0L) {
                throw DomainException.unprocessable(
                        ReasonCode.INSUFFICIENT_FUNDS,
                        "Available balance is below the requested transfer amount."
                );
            }
            newBalances.put(acc.id(), updated);
        }

        jdbc.sql("""
                INSERT INTO journal_entries (id, transfer_id, entry_type, currency, description)
                VALUES (:id, :transferId, :entryType, :currency, :description)
                """)
                .param("id", entry.id())
                .param("transferId", entry.transferId())
                .param("entryType", entry.entryType().name())
                .param("currency", entry.currency().name())
                .param("description", entry.description())
                .update();

        for (LedgerPosting posting : entry.postings()) {
            jdbc.sql("""
                    INSERT INTO ledger_postings (id, journal_entry_id, ledger_account_id, direction, amount_minor)
                    VALUES (:id, :entryId, :accountId, :direction, :amountMinor)
                    """)
                    .param("id", UuidCreator.getTimeOrderedEpoch())
                    .param("entryId", entry.id())
                    .param("accountId", posting.ledgerAccountId())
                    .param("direction", posting.direction().name())
                    .param("amountMinor", posting.amountMinor())
                    .update();
        }

        for (UUID accountId : sortedAccountIds) {
            Long updatedBalance = newBalances.get(accountId);
            if (updatedBalance != null) {
                jdbc.sql("""
                        UPDATE ledger_accounts
                        SET available_balance_minor = :balance, updated_at = NOW()
                        WHERE id = :id
                        """)
                        .param("balance", updatedBalance)
                        .param("id", accountId)
                        .update();
            }
        }

        return entry.id();
    }

    long queryAvailableBalance(UUID accountId) {
        Long balance = jdbc.sql("SELECT available_balance_minor FROM ledger_accounts WHERE id = :id")
                .param("id", accountId)
                .query(Long.class)
                .single();
        return balance;
    }

    long countUnbalancedJournals() {
        Long count = jdbc.sql("""
                SELECT COUNT(*)
                FROM (
                    SELECT journal_entry_id,
                           SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END) AS debits,
                           SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END) AS credits
                    FROM ledger_postings
                    GROUP BY journal_entry_id
                    HAVING SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END)
                        <> SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END)
                ) unbalanced
                """)
                .query(Long.class)
                .single();
        return count;
    }
}
