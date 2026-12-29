package dev.mwirigi.switchsandbox.payment;

public record SubmitPaymentResult(
        PaymentTransferView transfer,
        boolean replayed
) {
}
