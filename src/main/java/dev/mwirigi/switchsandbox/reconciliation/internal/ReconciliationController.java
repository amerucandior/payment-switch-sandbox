package dev.mwirigi.switchsandbox.reconciliation.internal;

import dev.mwirigi.switchsandbox.reconciliation.ClearingBatchView;
import dev.mwirigi.switchsandbox.reconciliation.ReconciliationService;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.PrincipalContext;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/v1/admin/reconciliation/batches")
class ReconciliationController {

    private final ReconciliationService reconciliationService;

    record TriggerReconciliationRequest(
            @NotBlank @Size(min = 1, max = 128) String fileName,
            @NotNull LocalDate settlementDate
    ) {
    }

    ReconciliationController(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @PostMapping
    ResponseEntity<ClearingBatchView> triggerFromDropDir(
            @Valid @RequestBody TriggerReconciliationRequest body,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        ClearingBatchView view = reconciliationService.reconcileFromDropDirectory(
                principal, body.fileName(), body.settlementDate()
        );
        HttpStatus status = view.duplicateBatch() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(view);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ClearingBatchView> uploadCsv(
            @RequestParam("file") MultipartFile file,
            @RequestParam("settlementDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate settlementDate,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw DomainException.unprocessable(ReasonCode.INVALID_CLEARING_FILE, "Failed to read uploaded CSV file.");
        }
        ClearingBatchView view = reconciliationService.reconcileUploadedCsv(
                principal, file.getOriginalFilename(), bytes, settlementDate
        );
        HttpStatus status = view.duplicateBatch() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(view);
    }

    @GetMapping("/{batchId}")
    ResponseEntity<ClearingBatchView> getBatch(
            @PathVariable UUID batchId,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        return ResponseEntity.ok(reconciliationService.getBatch(principal, batchId));
    }
}
