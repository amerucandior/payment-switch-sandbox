package dev.mwirigi.switchsandbox.payment.internal;

import dev.mwirigi.switchsandbox.payment.PaymentIntakeService;
import dev.mwirigi.switchsandbox.payment.PaymentQueryService;
import dev.mwirigi.switchsandbox.payment.PaymentTransferView;
import dev.mwirigi.switchsandbox.payment.SubmitPaymentCommand;
import dev.mwirigi.switchsandbox.payment.SubmitPaymentResult;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.Money;
import dev.mwirigi.switchsandbox.shared.PrincipalContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/v1/payments")
class PaymentController {

    private final PaymentIntakeService intakeService;
    private final PaymentQueryService queryService;

    record SubmitPaymentRequest(
            @NotNull @Positive Long amountMinor,
            @NotBlank @Size(min = 3, max = 3) String currency,
            @NotBlank @Size(min = 2, max = 32) String beneficiaryCode,
            @NotBlank @Size(min = 4, max = 34) String beneficiaryAccount,
            @NotBlank @Size(min = 1, max = 64) String reference
    ) {
    }

    PaymentController(PaymentIntakeService intakeService, PaymentQueryService queryService) {
        this.intakeService = intakeService;
        this.queryService = queryService;
    }

    @PostMapping
    ResponseEntity<PaymentTransferView> submitPayment(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody SubmitPaymentRequest body,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        Money money = Money.of(body.amountMinor(), body.currency());
        SubmitPaymentResult result = intakeService.submit(
                principal,
                idempotencyKey,
                new SubmitPaymentCommand(money, body.beneficiaryCode(), body.beneficiaryAccount(), body.reference())
        );

        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .header(HttpHeaders.LOCATION, "/v1/payments/" + result.transfer().transferId())
                .body(result.transfer());
    }

    @GetMapping("/{transferId}")
    ResponseEntity<PaymentTransferView> getPayment(
            @PathVariable UUID transferId,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        PaymentTransferView view = queryService.findMerchantTransfer(principal, transferId);
        return ResponseEntity.ok(view);
    }
}
