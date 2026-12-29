package dev.mwirigi.switchsandbox.payment.internal;

import dev.mwirigi.switchsandbox.ledger.LedgerService;
import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStateMachine;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;
import dev.mwirigi.switchsandbox.payment.PaymentTransferView;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.payment.SuspenseResolution;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.Money;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
class DefaultPaymentTransitionService implements PaymentTransitionService {

    private static final Logger log = LoggerFactory.getLogger(DefaultPaymentTransitionService.class);

    private final JdbcPaymentRepository repository;
    private final LedgerService ledgerService;
    private final Clock clock;

    DefaultPaymentTransitionService(
            JdbcPaymentRepository repository,
            LedgerService ledgerService,
            Clock clock
    ) {
        this.repository = repository;
        this.ledgerService = ledgerService;
        this.clock = clock;
    }

    @Override
    @Transactional
    public PaymentTransfer markForwarded(UUID transferId, String acquirerReference) {
        PaymentTransfer current = lockTransfer(transferId);
        if (current.status() == PaymentTransferStatus.SUSPENSE_HOLD) {
            // Operator SAF replay acknowledged while in SUSPENSE_HOLD: retain SUSPENSE_HOLD until callback or recon
            return repository.updateStatusWithCas(
                    current.id(), current.version(), PaymentTransferStatus.SUSPENSE_HOLD,
                    acquirerReference, null, clock.instant()
            );
        }
        PaymentTransferStateMachine.requireTransition(current.status(), PaymentTransferStatus.FORWARDED);
        PaymentTransfer updated = repository.updateStatusWithCas(
                current.id(), current.version(), PaymentTransferStatus.FORWARDED,
                acquirerReference, null, clock.instant()
        );
        log.info("domain_event=payment_transfer.forwarded transferId={} acquirerReference={}",
                transferId, acquirerReference);
        return updated;
    }

    @Override
    @Transactional
    public PaymentTransfer settleTransfer(UUID transferId, String acquirerReference) {
        PaymentTransfer current = lockTransfer(transferId);
        PaymentTransferStateMachine.requireTransition(current.status(), PaymentTransferStatus.SETTLED);

        ledgerService.postSettlement(transferId, new Money(current.amountMinor(), current.currency()));
        PaymentTransfer updated = repository.updateStatusWithCas(
                current.id(), current.version(), PaymentTransferStatus.SETTLED,
                acquirerReference, null, clock.instant()
        );
        log.info("domain_event=payment_transfer.settled transferId={} currency={} amountMinor={}",
                transferId, current.currency(), current.amountMinor());
        return updated;
    }

    @Override
    @Transactional
    public PaymentTransfer declineAndReverseTransfer(UUID transferId, String failureReason) {
        PaymentTransfer current = lockTransfer(transferId);
        String reason = (failureReason == null || failureReason.isBlank()) ? "DECLINED_BY_ACQUIRER" : failureReason;

        if (current.status() == PaymentTransferStatus.SUSPENSE_HOLD) {
            PaymentTransferStateMachine.requireTransition(current.status(), PaymentTransferStatus.REVERSED);
            ledgerService.postReversal(current.merchantId(), transferId,
                    new Money(current.amountMinor(), current.currency()), reason);
            PaymentTransfer reversed = repository.updateStatusWithCas(
                    current.id(), current.version(), PaymentTransferStatus.REVERSED,
                    null, reason, clock.instant()
            );
            log.info("domain_event=payment_transfer.reversed transferId={} reason={}", transferId, reason);
            return reversed;
        }

        PaymentTransferStateMachine.requireTransition(current.status(), PaymentTransferStatus.DECLINED);
        PaymentTransfer declined = repository.updateStatusWithCas(
                current.id(), current.version(), PaymentTransferStatus.DECLINED,
                null, reason, clock.instant()
        );
        PaymentTransferStateMachine.requireTransition(declined.status(), PaymentTransferStatus.REVERSED);
        ledgerService.postReversal(current.merchantId(), transferId,
                new Money(current.amountMinor(), current.currency()), reason);
        PaymentTransfer reversed = repository.updateStatusWithCas(
                declined.id(), declined.version(), PaymentTransferStatus.REVERSED,
                null, reason, clock.instant()
        );
        log.info("domain_event=payment_transfer.declined transferId={} reason={}", transferId, reason);
        log.info("domain_event=payment_transfer.reversed transferId={} reason={}", transferId, reason);
        return reversed;
    }

    @Override
    @Transactional
    public PaymentTransfer holdInSuspense(UUID transferId, String failureReason) {
        PaymentTransfer current = lockTransfer(transferId);
        if (current.status() == PaymentTransferStatus.SUSPENSE_HOLD) {
            return current;
        }
        PaymentTransferStateMachine.requireTransition(current.status(), PaymentTransferStatus.SUSPENSE_HOLD);
        PaymentTransfer held = repository.updateStatusWithCas(
                current.id(), current.version(), PaymentTransferStatus.SUSPENSE_HOLD,
                null, failureReason, clock.instant()
        );
        log.warn("domain_event=payment_transfer.held_in_suspense transferId={} reason={}", transferId, failureReason);
        return held;
    }

    @Override
    @Transactional
    public PaymentTransferView resolveSuspenseTransfer(
            AuthenticatedPrincipal principal,
            UUID transferId,
            SuspenseResolution resolution,
            String operatorReason,
            String externalReference
    ) {
        principal.requireOperator();
        PaymentTransfer current = lockTransfer(transferId);
        if (current.status() != PaymentTransferStatus.SUSPENSE_HOLD) {
            throw DomainException.conflict(
                    ReasonCode.INVALID_STATE_TRANSITION,
                    "Only transfers in SUSPENSE_HOLD can be resolved manually; current status is " + current.status() + "."
            );
        }

        PaymentTransfer resolved = switch (resolution) {
            case SETTLE -> {
                ledgerService.postSettlement(transferId, new Money(current.amountMinor(), current.currency()));
                PaymentTransfer settled = repository.updateStatusWithCas(
                        current.id(), current.version(), PaymentTransferStatus.SETTLED,
                        externalReference, "OPERATOR_SETTLE: " + operatorReason, clock.instant()
                );
                log.info("domain_event=payment_transfer.settled transferId={} actor=OPERATOR", transferId);
                yield settled;
            }
            case REVERSE -> {
                ledgerService.postReversal(
                        current.merchantId(), transferId,
                        new Money(current.amountMinor(), current.currency()),
                        "OPERATOR_REVERSE: " + operatorReason
                );
                PaymentTransfer reversed = repository.updateStatusWithCas(
                        current.id(), current.version(), PaymentTransferStatus.REVERSED,
                        null, "OPERATOR_REVERSE: " + operatorReason, clock.instant()
                );
                log.info("domain_event=payment_transfer.reversed transferId={} actor=OPERATOR", transferId);
                yield reversed;
            }
        };
        return resolved.toView();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PaymentTransfer> findById(UUID transferId) {
        return repository.findById(transferId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PaymentTransfer> findTransfersForSettlementDate(LocalDate settlementDate) {
        return repository.findBySettlementDate(settlementDate);
    }

    private PaymentTransfer lockTransfer(UUID transferId) {
        return repository.findByIdForUpdate(transferId)
                .orElseThrow(() -> DomainException.notFound(
                        ReasonCode.TRANSFER_NOT_FOUND,
                        "Payment transfer " + transferId + " was not found."
                ));
    }
}
