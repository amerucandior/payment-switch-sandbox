package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;

import java.util.UUID;

public interface PaymentQueryService {

    PaymentTransferView findMerchantTransfer(AuthenticatedPrincipal principal, UUID transferId);
}
