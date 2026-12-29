package dev.mwirigi.switchsandbox.payment.internal;

import dev.mwirigi.switchsandbox.payment.PaymentQueryService;
import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferView;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@Transactional(readOnly = true)
class DefaultPaymentQueryService implements PaymentQueryService {

    private final JdbcPaymentRepository repository;

    DefaultPaymentQueryService(JdbcPaymentRepository repository) {
        this.repository = repository;
    }

    @Override
    public PaymentTransferView findMerchantTransfer(AuthenticatedPrincipal principal, UUID transferId) {
        UUID merchantId = principal.requireMerchantId();
        return repository.findByMerchantAndId(merchantId, transferId)
                .map(PaymentTransfer::toView)
                .orElseThrow(() -> DomainException.notFound(
                        ReasonCode.TRANSFER_NOT_FOUND,
                        "Payment transfer " + transferId + " was not found."
                ));
    }
}
