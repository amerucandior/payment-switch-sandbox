package dev.mwirigi.switchsandbox.saf.internal;

import dev.mwirigi.switchsandbox.saf.SafDlqItemView;
import dev.mwirigi.switchsandbox.saf.SafDlqPageView;
import dev.mwirigi.switchsandbox.saf.SafDlqService;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.PrincipalContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Validated
@RestController
@RequestMapping("/v1/admin/saf/dlq")
class SafAdminController {

    private final SafDlqService safDlqService;

    record OperatorReplayRequest(
            @NotBlank @Size(min = 5, max = 255) String operatorReason
    ) {
    }

    SafAdminController(SafDlqService safDlqService) {
        this.safDlqService = safDlqService;
    }

    @GetMapping
    ResponseEntity<SafDlqPageView> listDlq(
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        return ResponseEntity.ok(safDlqService.listDeadLetterMessages(principal, limit, offset));
    }

    @PostMapping("/{messageId}/replay")
    ResponseEntity<SafDlqItemView> replay(
            @PathVariable UUID messageId,
            @Valid @RequestBody OperatorReplayRequest body,
            HttpServletRequest request
    ) {
        AuthenticatedPrincipal principal = PrincipalContext.requirePrincipal(request);
        SafDlqItemView item = safDlqService.replayDeadLetterMessage(principal, messageId, body.operatorReason());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(item);
    }
}
