package dev.mwirigi.switchsandbox.ledger;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.Money;

import java.util.UUID;

/**
 * Deep module interface for immutable integer minor-unit double-entry accounting (BR-01..BR-04).
 */
public interface LedgerService {

    UUID postFunding(UUID merchantId, Money money, String description);

    UUID postReserve(UUID merchantId, UUID transferId, Money money);

    UUID postSettlement(UUID transferId, Money money);

    UUID postReversal(UUID merchantId, UUID transferId, Money money, String reason);

    long getMerchantAvailableBalance(UUID merchantId, CurrencyCode currency);

    long getSystemAccountBalance(LedgerAccountType systemType, CurrencyCode currency);

    boolean verifyAllJournalsBalanced();
}
