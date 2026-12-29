package dev.mwirigi.switchsandbox.saf.internal;

import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStateMachine;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.saf.SafDlqItemView;
import dev.mwirigi.switchsandbox.saf.SafDlqPageView;
import dev.mwirigi.switchsandbox.saf.SafDlqService;
import dev.mwirigi.switchsandbox.saf.SafOutboxStateMachine;
import dev.mwirigi.switchsandbox.saf.SafOutboxStatus;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Service
class DefaultSafDlqService implements SafDlqService {

    private static final Logger log = LoggerFactory.getLogger(DefaultSafDlqService.class);

    private final JdbcSafOutboxRepository repository;
    private final AcquirerGateway acquirerGateway;
    private final SafOutcomeFinalizer outcomeFinalizer;
    private final PaymentTransitionService paymentTransitionService;
    private final SwitchProperties properties;
    private final Clock clock;

    DefaultSafDlqService(
            JdbcSafOutboxRepository repository,
            AcquirerGateway acquirerGateway,
            SafOutcomeFinalizer outcomeFinalizer,
            PaymentTransitionService paymentTransitionService,
            SwitchProperties properties,
            Clock clock
    ) {
        this.repository = repository;
        this.acquirerGateway = acquirerGateway;
        this.outcomeFinalizer = outcomeFinalizer;
        this.paymentTransitionService = paymentTransitionService;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${switch.saf.poll-interval-ms:250}")
    void scheduledPoll() {
        if (!properties.saf().enabled()) {
            return;
        }
        processDueMessagesOnce();
    }

    /**
     * Three-phase SAF dispatch: (1) short SKIP LOCKED claim tx, (2) outbound HTTP outside any tx,
     * (3) short finalize tx.
     */
    @Override
    public int processDueMessagesOnce() {
        List<JdbcSafOutboxRepository.ClaimedSafMessage> claimed = repository.claimDueBatch(
                properties.saf().batchSize(),
                properties.saf().leaseSeconds(),
                clock.instant()
        );
        for (JdbcSafOutboxRepository.ClaimedSafMessage msg : claimed) {
            boolean alreadyTerminal = paymentTransitionService.findById(msg.transferId())
                    .map(t -> PaymentTransferStateMachine.isTerminal(t.status()))
                    .orElse(false);
            if (alreadyTerminal) {
                outcomeFinalizer.retireAlreadyTerminal(msg);
                continue;
            }
            AcquirerGateway.DispatchOutcome outcome = acquirerGateway.dispatch(msg.transferId(), msg.payloadJson());
            outcomeFinalizer.finalizeOutcome(msg, outcome);
        }
        return claimed.size();
    }

    @Override
    @Transactional(readOnly = true)
    public SafDlqPageView listDeadLetterMessages(AuthenticatedPrincipal principal, int limit, int offset) {
        principal.requireOperator();
        if (limit < 1 || limit > 100 || offset < 0) {
            throw DomainException.badRequest(
                    ReasonCode.VALIDATION_ERROR,
                    "Pagination bounds require 1 <= limit <= 100 and offset >= 0."
            );
        }
        List<SafDlqItemView> items = repository.listDeadLetter(limit, offset);
        long total = repository.countDeadLetter();
        return new SafDlqPageView(items, limit, offset, total);
    }

    @Override
    @Transactional
    public SafDlqItemView replayDeadLetterMessage(
            AuthenticatedPrincipal principal,
            UUID messageId,
            String operatorReason
    ) {
        principal.requireOperator();
        SafDlqItemView locked = repository.findByIdForUpdate(messageId)
                .orElseThrow(() -> DomainException.notFound(
                        ReasonCode.SAF_MESSAGE_NOT_FOUND,
                        "SAF outbox message " + messageId + " was not found."
                ));

        SafOutboxStateMachine.requireTransition(locked.status(), SafOutboxStatus.PENDING);

        PaymentTransfer transfer = paymentTransitionService.findById(locked.transferId())
                .orElseThrow(() -> DomainException.notFound(
                        ReasonCode.TRANSFER_NOT_FOUND,
                        "Linked transfer " + locked.transferId() + " was not found."
                ));

        if (PaymentTransferStateMachine.isTerminal(transfer.status())) {
            throw DomainException.conflict(
                    ReasonCode.TRANSFER_ALREADY_FINALIZED,
                    "Cannot replay SAF message because transfer is already " + transfer.status() + "."
            );
        }
        if (transfer.status() != PaymentTransferStatus.SUSPENSE_HOLD) {
            throw DomainException.conflict(
                    ReasonCode.INVALID_STATE_TRANSITION,
                    "SAF DLQ replay requires transfer in SUSPENSE_HOLD; current status is " + transfer.status() + "."
            );
        }

        SafDlqItemView replayed = repository.resetForOperatorReplay(messageId, operatorReason.trim(), clock.instant());
        log.info("domain_event=saf_outbox_message.replayed messageId={} transferId={} replayCount={}",
                replayed.messageId(), replayed.transferId(), replayed.replayCount());
        return replayed;
    }
}
