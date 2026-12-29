package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.CurrencyCode;

import java.time.Instant;
import java.util.UUID;

public record PaymentTransferView(
        UUID transferId,
        UUID merchantId,
        long amountMinor,
        CurrencyCode currency,
        PaymentTransferStatus status,
        String beneficiaryCode,
        String beneficiaryAccountMasked,
        String reference,
        String acquirerReference,
        String failureReason,
        Instant createdAt,
        Instant updatedAt
) {
}
