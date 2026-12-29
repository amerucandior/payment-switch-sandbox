package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;

public interface PaymentIntakeService {

    SubmitPaymentResult submit(
            AuthenticatedPrincipal principal,
            String idempotencyKey,
            SubmitPaymentCommand command
    );
}
