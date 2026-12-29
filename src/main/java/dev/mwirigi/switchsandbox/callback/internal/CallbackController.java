package dev.mwirigi.switchsandbox.callback.internal;

import dev.mwirigi.switchsandbox.callback.CallbackAckView;
import dev.mwirigi.switchsandbox.callback.CallbackProcessingService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/callbacks")
class CallbackController {

    private final CallbackProcessingService callbackProcessingService;

    CallbackController(CallbackProcessingService callbackProcessingService) {
        this.callbackProcessingService = callbackProcessingService;
    }

    @PostMapping("/acquirer")
    ResponseEntity<CallbackAckView> receiveAcquirerCallback(
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Nonce", required = false) String nonce,
            @RequestBody byte[] rawBody,
            HttpServletRequest request
    ) {
        CallbackAckView ack = callbackProcessingService.processAcquirerCallback(
                rawBody, signature, timestamp, nonce, request
        );
        return ResponseEntity.ok(ack);
    }
}
