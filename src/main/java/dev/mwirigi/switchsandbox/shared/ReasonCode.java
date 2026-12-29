package dev.mwirigi.switchsandbox.shared;

/**
 * Stable machine-readable RFC 7807 reason_code values shared across all API errors.
 */
public enum ReasonCode {
    VALIDATION_ERROR(400, "Validation Error", "validation-error"),
    AUTHENTICATION_REQUIRED(401, "Authentication Required", "authentication-required"),
    INVALID_API_KEY(401, "Invalid API Key", "invalid-api-key"),
    CALLBACK_MTLS_INVALID(401, "Callback mTLS Identity Invalid", "callback-mtls-invalid"),
    CALLBACK_SIGNATURE_INVALID(401, "Callback HMAC Signature Invalid", "callback-signature-invalid"),
    CALLBACK_TIMESTAMP_EXPIRED(401, "Callback Timestamp Outside Replay Window", "callback-timestamp-expired"),
    INSUFFICIENT_ROLE(403, "Insufficient Role", "insufficient-role"),
    TRANSFER_NOT_FOUND(404, "Payment Transfer Not Found", "transfer-not-found"),
    SAF_MESSAGE_NOT_FOUND(404, "SAF Outbox Message Not Found", "saf-message-not-found"),
    CLEARING_BATCH_NOT_FOUND(404, "Clearing Batch Not Found", "clearing-batch-not-found"),
    CLEARING_FILE_NOT_FOUND(404, "Clearing File Not Found", "clearing-file-not-found"),
    IDEMPOTENCY_IN_FLIGHT(409, "Idempotent Request In Flight", "idempotency-in-flight"),
    CALLBACK_NONCE_REPLAYED(409, "Callback Nonce Already Used", "callback-nonce-replayed"),
    INVALID_STATE_TRANSITION(409, "Invalid State Transition", "invalid-state-transition"),
    TRANSFER_ALREADY_FINALIZED(409, "Payment Transfer Already Finalized", "transfer-already-finalized"),
    OPTIMISTIC_LOCK_CONFLICT(409, "Concurrent Update Conflict", "optimistic-lock-conflict"),
    IDEMPOTENCY_PAYLOAD_MISMATCH(422, "Idempotency Payload Mismatch", "idempotency-payload-mismatch"),
    UNSUPPORTED_CURRENCY(422, "Unsupported Currency", "unsupported-currency"),
    INSUFFICIENT_FUNDS(422, "Insufficient Merchant Operating Funds", "insufficient-funds"),
    UNBALANCED_JOURNAL_ENTRY(422, "Unbalanced Double-Entry Journal", "unbalanced-journal-entry"),
    MIXED_CURRENCY_JOURNAL_ENTRY(422, "Mixed-Currency Double-Entry Journal", "mixed-currency-journal-entry"),
    INVALID_CLEARING_FILE(422, "Invalid EOD Clearing CSV File", "invalid-clearing-file"),
    INTERNAL_ERROR(500, "Internal Server Error", "internal-error"),
    SERVICE_UNAVAILABLE(503, "Service Unavailable", "service-unavailable");

    private final int httpStatus;
    private final String title;
    private final String slug;

    ReasonCode(int httpStatus, String title, String slug) {
        this.httpStatus = httpStatus;
        this.title = title;
        this.slug = slug;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String title() {
        return title;
    }

    public String typeUri() {
        return "https://switch-sandbox.local/errors/" + slug;
    }
}
