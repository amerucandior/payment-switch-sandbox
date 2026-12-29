package dev.mwirigi.switchsandbox.callback;

import jakarta.servlet.http.HttpServletRequest;

public interface CallbackProcessingService {

    CallbackAckView processAcquirerCallback(
            byte[] rawBody,
            String signatureHex,
            String timestampHeader,
            String nonce,
            HttpServletRequest request
    );
}
