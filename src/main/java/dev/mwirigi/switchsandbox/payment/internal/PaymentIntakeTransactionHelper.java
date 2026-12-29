package dev.mwirigi.switchsandbox.payment.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.ledger.LedgerService;
import dev.mwirigi.switchsandbox.payment.PaymentOutboxPort;
import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;
import dev.mwirigi.switchsandbox.payment.PaymentTransferView;
import dev.mwirigi.switchsandbox.payment.SubmitPaymentCommand;
import dev.mwirigi.switchsandbox.shared.AccountMasker;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Isolated @Transactional unit of work ensuring transfer insert, balanced reserve journal,
 * SAF outbox enqueue, and idempotency COMPLETED update commit atomically (BR-06).
 */
@Service
class PaymentIntakeTransactionHelper {

    private final JdbcPaymentRepository paymentRepository;
    private final LedgerService ledgerService;
    private final PaymentOutboxPort outboxPort;
    private final IdempotencyLockService idempotencyLockService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    PaymentIntakeTransactionHelper(
            JdbcPaymentRepository paymentRepository,
            LedgerService ledgerService,
            PaymentOutboxPort outboxPort,
            IdempotencyLockService idempotencyLockService,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.paymentRepository = paymentRepository;
        this.ledgerService = ledgerService;
        this.outboxPort = outboxPort;
        this.idempotencyLockService = idempotencyLockService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional
    public PaymentTransferView executeAtomicReserveAndEnqueue(
            UUID merchantId,
            UUID idempotencyRecordId,
            SubmitPaymentCommand command
    ) {
        UUID transferId = UuidCreator.getTimeOrderedEpoch();
        Instant now = clock.instant();
        String maskedAccount = AccountMasker.maskBeneficiaryAccount(command.beneficiaryAccount());

        PaymentTransfer inserted = paymentRepository.insert(new PaymentTransfer(
                transferId,
                merchantId,
                command.money().amountMinor(),
                command.money().currency(),
                PaymentTransferStatus.ACCEPTED,
                command.beneficiaryCode().trim(),
                maskedAccount,
                command.reference().trim(),
                null,
                null,
                0L,
                now,
                now
        ));

        ledgerService.postReserve(merchantId, transferId, command.money());

        String outboxPayload = objectMapper.writeValueAsString(Map.of(
                "transferId", transferId.toString(),
                "merchantId", merchantId.toString(),
                "amountMinor", command.money().amountMinor(),
                "currency", command.money().currency().name(),
                "beneficiaryCode", inserted.beneficiaryCode(),
                "beneficiaryAccountMasked", maskedAccount,
                "reference", inserted.reference()
        ));
        outboxPort.enqueueWithinCurrentTransaction(transferId, outboxPayload);

        PaymentTransferView view = inserted.toView();
        String serializedView = objectMapper.writeValueAsString(view);
        idempotencyLockService.completeWithinCurrentTransaction(idempotencyRecordId, transferId, 202, serializedView);

        return view;
    }
}
