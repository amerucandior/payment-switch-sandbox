package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.Money;

public record SubmitPaymentCommand(
        Money money,
        String beneficiaryCode,
        String beneficiaryAccount,
        String reference
) {
}
