package dev.mwirigi.switchsandbox.saf.internal;

import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStateMachine;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.saf.BackoffCalculator;
import dev.mwirigi.switchsandbox.saf.SafOutboxStateMachine;
import dev.mwirigi.switchsandbox.saf.SafOutboxStatus;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * Isolated @Transactional finalizer invoked AFTER outbound acquirer HTTP call completes.
 */
@Service
class SafOutcomeFinalizer {

    private static final Logger log = LoggerFactory.getLogger(SafOutcomeFinalizer.class);

    private final JdbcSafOutboxRepository repository;
    private final PaymentTransitionService paymentTransitionService;
    private final SwitchProperties properties;
    private final Clock clock;

    SafOutcomeFinalizer(
            JdbcSafOutboxRepository repository,
            PaymentTransitionService paymentTransitionService,
            SwitchProperties properties,
            Clock clock
    ) {
        this.repository = repository;
        this.paymentTransitionService = paymentTransitionService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public void retireAlreadyTerminal(JdbcSafOutboxRepository.ClaimedSafMessage message) {
        repository.markDelivered(message.id(), message.attemptCount(), clock.instant());
    }

    @Transactional
    public void finalizeOutcome(
            JdbcSafOutboxRepository.ClaimedSafMessage message,
            AcquirerGateway.DispatchOutcome outcome
    ) {
        Instant now = clock.instant();
        PaymentTransfer current = paymentTransitionService.findById(message.transferId()).orElse(null);
        if (current != null && PaymentTransferStateMachine.isTerminal(current.status())) {
            repository.markDelivered(message.id(), message.attemptCount(), now);
            return;
        }
        int newAttempt = message.attemptCount() + 1;

        switch (outcome) {
            case AcquirerGateway.Acknowledged ack -> {
                SafOutboxStateMachine.requireTransition(message.status(), SafOutboxStatus.DELIVERED);
                paymentTransitionService.markForwarded(message.transferId(), ack.acquirerReference());
                repository.markDelivered(message.id(), newAttempt, now);
            }
            case AcquirerGateway.PermanentRejection reject -> {
                SafOutboxStateMachine.requireTransition(message.status(), SafOutboxStatus.FAILED_PERMANENT);
                paymentTransitionService.declineAndReverseTransfer(
                        message.transferId(), reject.errorCode() + ": " + reject.detail());
                repository.markFailedPermanent(message.id(), newAttempt, reject.errorCode(), now);
            }
            case AcquirerGateway.TransientFailure transientFailure -> {
                if (newAttempt >= message.maxAttempts()) {
                    SafOutboxStateMachine.requireTransition(message.status(), SafOutboxStatus.DEAD_LETTERED);
                    paymentTransitionService.holdInSuspense(
                            message.transferId(),
                            "SAF retries exhausted (" + newAttempt + "): " + transientFailure.errorCode()
                    );
                    repository.markDeadLettered(message.id(), newAttempt, transientFailure.errorCode(), now);
                    log.warn("domain_event=saf_outbox_message.dead_lettered messageId={} transferId={} error={}",
                            message.id(), message.transferId(), transientFailure.errorCode());
                } else {
                    SafOutboxStateMachine.requireTransition(message.status(), SafOutboxStatus.RETRY_SCHEDULED);
                    long delayMs = BackoffCalculator.computeFullJitterDelayMs(
                            newAttempt,
                            properties.saf().baseBackoffMs(),
                            properties.saf().maxBackoffMs()
                    );
                    repository.scheduleRetry(
                            message.id(), newAttempt, now.plusMillis(delayMs), transientFailure.errorCode(), now
                    );
                }
            }
        }
    }
}
