package dev.mwirigi.switchsandbox.callback;

import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;

import java.util.UUID;

public record CallbackAckView(
        String providerEventId,
        UUID transferId,
        PaymentTransferStatus transferStatus,
        boolean duplicate
) {
}
