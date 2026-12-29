package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;

import java.time.Instant;
import java.util.UUID;

public record PaymentTransfer(
        UUID id,
        UUID merchantId,
        long amountMinor,
        CurrencyCode currency,
        PaymentTransferStatus status,
        String beneficiaryCode,
        String beneficiaryAccountMasked,
        String reference,
        String acquirerReference,
        String failureReason,
        long version,
        Instant createdAt,
        Instant updatedAt
) {

    public PaymentTransferView toView() {
        return new PaymentTransferView(
                id,
                merchantId,
                amountMinor,
                currency,
                status,
                beneficiaryCode,
                beneficiaryAccountMasked,
                reference,
                acquirerReference,
                failureReason,
                createdAt,
                updatedAt
        );
    }
}
