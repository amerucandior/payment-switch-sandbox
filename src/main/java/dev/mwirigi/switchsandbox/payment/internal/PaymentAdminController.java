package dev.mwirigi.switchsandbox.payment.internal;

import dev.mwirigi.switchsandbox.payment.PaymentTransferView;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.payment.SuspenseResolution;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.PrincipalContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/v1/admin/transfers")
class PaymentAdminController {

    private final PaymentTransitionService transitionService;

    record ResolveSuspenseRequest(
            @NotNull SuspenseResolution resolution,
            @NotBlank @Size(min = 5, max = 255) String operatorReason,
            @Size(max = 128) String externalReference
    ) {
    }

    PaymentAdminController(PaymentTransitionService transitionService) {
        this.transitionService = transitionService;
    }

    @PostMapping("/{transferId}/resolve")
    ResponseEntity<PaymentTransferView> resolveSuspense(
            @PathVariable UUID transferId,
            @Valid @RequestBody ResolveSuspenseRequest body,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        PaymentTransferView view = transitionService.resolveSuspenseTransfer(
                principal,
                transferId,
                body.resolution(),
                body.operatorReason().trim(),
                body.externalReference()
        );
        return ResponseEntity.ok(view);
    }
}
