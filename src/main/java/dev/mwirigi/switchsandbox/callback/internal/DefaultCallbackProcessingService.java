package dev.mwirigi.switchsandbox.callback.internal;

import dev.mwirigi.switchsandbox.callback.CallbackAckView;
import dev.mwirigi.switchsandbox.callback.CallbackOutcome;
import dev.mwirigi.switchsandbox.callback.CallbackProcessingService;
import dev.mwirigi.switchsandbox.callback.HmacReplayVerifier;
import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import dev.mwirigi.switchsandbox.shared.SwitchMetrics;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
class CallbackTransactionalApplier {

    private final JdbcCallbackReceiptRepository receiptRepository;
    private final PaymentTransitionService paymentTransitionService;

    CallbackTransactionalApplier(
            JdbcCallbackReceiptRepository receiptRepository,
            PaymentTransitionService paymentTransitionService
    ) {
        this.receiptRepository = receiptRepository;
        this.paymentTransitionService = paymentTransitionService;
    }

    @Transactional
    public CallbackAckView applyVerifiedCallback(
            DefaultCallbackProcessingService.AcquirerCallbackPayload payload,
            String nonce,
            long timestampEpoch,
            String payloadSha256,
            String certIdentity
    ) {
        Optional<JdbcCallbackReceiptRepository.StoredReceipt> existing =
                receiptRepository.findByProviderEventId(payload.providerEventId());
        if (existing.isPresent()) {
            JdbcCallbackReceiptRepository.StoredReceipt stored = existing.get();
            if (!stored.payloadSha256().equals(payloadSha256)) {
                throw DomainException.conflict(
                        ReasonCode.CALLBACK_NONCE_REPLAYED,
                        "Provider event ID was previously received with a different payload."
                );
            }
            PaymentTransfer transfer = paymentTransitionService.findById(stored.transferId())
                    .orElseThrow(() -> DomainException.notFound(
                            ReasonCode.TRANSFER_NOT_FOUND,
                            "Payment transfer " + stored.transferId() + " was not found."
                    ));
            return new CallbackAckView(payload.providerEventId(), transfer.id(), transfer.status(), true);
        }

        PaymentTransfer current = paymentTransitionService.findById(payload.transferId())
                .orElseThrow(() -> DomainException.notFound(
                        ReasonCode.TRANSFER_NOT_FOUND,
                        "Payment transfer " + payload.transferId() + " was not found."
                ));

        CurrencyCode callbackCurrency = CurrencyCode.parseStrict(payload.currency());
        if (current.amountMinor() != payload.amountMinor() || current.currency() != callbackCurrency) {
            throw DomainException.conflict(
                    ReasonCode.INVALID_STATE_TRANSITION,
                    "Callback amount/currency does not match recorded transfer parameters."
            );
        }

        int inserted = receiptRepository.insertIgnoreConflict(
                payload.transferId(),
                payload.providerEventId(),
                nonce,
                timestampEpoch,
                payloadSha256,
                certIdentity,
                payload.outcome()
        );
        if (inserted == 0) {
            Optional<JdbcCallbackReceiptRepository.StoredReceipt> concurrentDup =
                    receiptRepository.findByProviderEventId(payload.providerEventId());
            if (concurrentDup.isPresent() && concurrentDup.get().payloadSha256().equals(payloadSha256)) {
                PaymentTransfer transfer = paymentTransitionService.findById(payload.transferId()).orElse(current);
                return new CallbackAckView(payload.providerEventId(), transfer.id(), transfer.status(), true);
            }
            throw DomainException.conflict(
                    ReasonCode.CALLBACK_NONCE_REPLAYED,
                    "Callback nonce has already been used."
            );
        }

        PaymentTransfer updated = switch (payload.outcome()) {
            case SETTLED -> paymentTransitionService.settleTransfer(
                    payload.transferId(), payload.acquirerReference());
            case DECLINED -> paymentTransitionService.declineAndReverseTransfer(
                    payload.transferId(), payload.reason());
        };
        return new CallbackAckView(payload.providerEventId(), updated.id(), updated.status(), false);
    }
}

@Service
class DefaultCallbackProcessingService implements CallbackProcessingService {

    record AcquirerCallbackPayload(
            @NotBlank @Size(max = 128) String providerEventId,
            @NotNull UUID transferId,
            @NotNull CallbackOutcome outcome,
            @NotNull @Positive Long amountMinor,
            @NotBlank @Size(min = 3, max = 3) String currency,
            @Size(max = 128) String acquirerReference,
            @Size(max = 255) String reason
    ) {
    }

    private final MtlsIdentityVerifier mtlsIdentityVerifier;
    private final SwitchProperties properties;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final CallbackTransactionalApplier transactionalApplier;
    private final SwitchMetrics metrics;

    DefaultCallbackProcessingService(
            MtlsIdentityVerifier mtlsIdentityVerifier,
            SwitchProperties properties,
            Clock clock,
            ObjectMapper objectMapper,
            Validator validator,
            CallbackTransactionalApplier transactionalApplier,
            SwitchMetrics metrics
    ) {
        this.mtlsIdentityVerifier = mtlsIdentityVerifier;
        this.properties = properties;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.transactionalApplier = transactionalApplier;
        this.metrics = metrics;
    }

    @Override
    public CallbackAckView processAcquirerCallback(
            byte[] rawBody,
            String signatureHex,
            String timestampHeader,
            String nonce,
            HttpServletRequest request
    ) {
        // 1. Verify synthetic mTLS identity + HMAC-SHA256 + replay window strictly before DB transaction
        String certIdentity = mtlsIdentityVerifier.verifyAndExtractIdentity(request);
        long timestampEpoch = HmacReplayVerifier.verify(
                properties.callback().hmacSecret(),
                properties.callback().replayWindowSeconds(),
                clock.instant().getEpochSecond(),
                timestampHeader,
                nonce,
                signatureHex,
                rawBody
        );

        // 2. Deserialize & validate payload
        AcquirerCallbackPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, AcquirerCallbackPayload.class);
        } catch (JacksonException ex) {
            throw DomainException.badRequest(ReasonCode.VALIDATION_ERROR, "Malformed callback JSON payload.");
        }

        Set<ConstraintViolation<AcquirerCallbackPayload>> violations = validator.validate(payload);
        if (!violations.isEmpty()) {
            List<DomainException.FieldViolation> fieldErrors = violations.stream()
                    .map(v -> new DomainException.FieldViolation(
                            v.getPropertyPath().toString(), "INVALID", v.getMessage()))
                    .toList();
            throw new DomainException(ReasonCode.VALIDATION_ERROR, "Callback payload validation failed.", fieldErrors);
        }

        String payloadSha256 = Sha256Util.sha256Hex(rawBody);
        CallbackAckView ack = transactionalApplier.applyVerifiedCallback(
                payload, nonce.trim(), timestampEpoch, payloadSha256, certIdentity
        );
        metrics.recordCallback(ack.duplicate() ? "duplicate" : payload.outcome().name().toLowerCase());
        return ack;
    }
}
