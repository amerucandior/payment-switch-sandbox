package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Deep module interface owning all post-intake PaymentTransfer state transitions and reconciliation reads.
 * Guarantees every state transition is guarded by PaymentTransferStateMachine and balanced LedgerService postings.
 */
public interface PaymentTransitionService {

    PaymentTransfer markForwarded(UUID transferId, String acquirerReference);

    PaymentTransfer settleTransfer(UUID transferId, String acquirerReference);

    PaymentTransfer declineAndReverseTransfer(UUID transferId, String failureReason);

    PaymentTransfer holdInSuspense(UUID transferId, String failureReason);

    PaymentTransferView resolveSuspenseTransfer(
            AuthenticatedPrincipal principal,
            UUID transferId,
            SuspenseResolution resolution,
            String operatorReason,
            String externalReference
    );

    Optional<PaymentTransfer> findById(UUID transferId);

    List<PaymentTransfer> findTransfersForSettlementDate(LocalDate settlementDate);
}
