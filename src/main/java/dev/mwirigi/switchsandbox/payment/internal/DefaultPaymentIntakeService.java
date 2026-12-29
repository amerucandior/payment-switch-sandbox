package dev.mwirigi.switchsandbox.payment.internal;

import dev.mwirigi.switchsandbox.payment.PaymentIntakeService;
import dev.mwirigi.switchsandbox.payment.PaymentTransferView;
import dev.mwirigi.switchsandbox.payment.SubmitPaymentCommand;
import dev.mwirigi.switchsandbox.payment.SubmitPaymentResult;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import dev.mwirigi.switchsandbox.shared.SwitchMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Service
class DefaultPaymentIntakeService implements PaymentIntakeService {

    private static final Logger log = LoggerFactory.getLogger(DefaultPaymentIntakeService.class);
    private static final String ENDPOINT = "POST /v1/payments";

    private final IdempotencyLockService idempotencyLockService;
    private final PaymentIntakeTransactionHelper transactionHelper;
    private final ObjectMapper objectMapper;
    private final SwitchMetrics metrics;

    DefaultPaymentIntakeService(
            IdempotencyLockService idempotencyLockService,
            PaymentIntakeTransactionHelper transactionHelper,
            ObjectMapper objectMapper,
            SwitchMetrics metrics
    ) {
        this.idempotencyLockService = idempotencyLockService;
        this.transactionHelper = transactionHelper;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    @Override
    public SubmitPaymentResult submit(
            AuthenticatedPrincipal principal,
            String idempotencyKey,
            SubmitPaymentCommand command
    ) {
        UUID merchantId = principal.requireMerchantId();
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw DomainException.badRequest(
                    ReasonCode.VALIDATION_ERROR,
                    "Header Idempotency-Key must be 1 to 128 non-blank characters."
            );
        }

        String canonicalPayload = canonicalRequestString(command);
        String payloadHash = Sha256Util.sha256Hex(canonicalPayload);

        IdempotencyLockService.AcquireOutcome outcome = idempotencyLockService.tryAcquire(
                merchantId, ENDPOINT, idempotencyKey.trim(), payloadHash
        );

        return switch (outcome) {
            case IdempotencyLockService.PayloadHashMismatch ignored -> throw DomainException.unprocessable(
                    ReasonCode.IDEMPOTENCY_PAYLOAD_MISMATCH,
                    "Idempotency-Key was previously used with a different payment payload."
            );
            case IdempotencyLockService.InFlightConflict ignored -> throw DomainException.conflict(
                    ReasonCode.IDEMPOTENCY_IN_FLIGHT,
                    "A request with this Idempotency-Key is currently in progress."
            );
            case IdempotencyLockService.CompletedReplay replay -> {
                metrics.recordPaymentSubmitted(command.money().currency(), "replayed");
                PaymentTransferView view = objectMapper.readValue(replay.responseBody(), PaymentTransferView.class);
                yield new SubmitPaymentResult(view, true);
            }
            case IdempotencyLockService.Acquired acquired -> {
                try {
                    PaymentTransferView view = transactionHelper.executeAtomicReserveAndEnqueue(
                            merchantId, acquired.recordId(), command
                    );
                    metrics.recordPaymentSubmitted(command.money().currency(), "accepted");
                    log.info("domain_event=payment_transfer.accepted transferId={} merchantId={} currency={} amountMinor={}",
                            view.transferId(), merchantId, view.currency(), view.amountMinor());
                    yield new SubmitPaymentResult(view, false);
                } catch (RuntimeException ex) {
                    metrics.recordPaymentSubmitted(command.money().currency(), "rejected");
                    idempotencyLockService.releaseOnFailure(acquired.recordId());
                    throw ex;
                }
            }
        };
    }

    private String canonicalRequestString(SubmitPaymentCommand command) {
        return command.money().amountMinor()
                + "|" + command.money().currency().name()
                + "|" + command.beneficiaryCode().trim()
                + "|" + command.beneficiaryAccount().trim()
                + "|" + command.reference().trim();
    }
}
