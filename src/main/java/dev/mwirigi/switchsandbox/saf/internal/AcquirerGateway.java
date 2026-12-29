package dev.mwirigi.switchsandbox.saf.internal;

import java.util.UUID;

/**
 * Anti-Corruption Layer (ACL) seam shielding SAF and Payment modules from downstream WireMock HTTP details.
 */
interface AcquirerGateway {

    sealed interface DispatchOutcome permits Acknowledged, PermanentRejection, TransientFailure {
    }

    record Acknowledged(String acquirerReference) implements DispatchOutcome {
    }

    record PermanentRejection(String errorCode, String detail) implements DispatchOutcome {
    }

    record TransientFailure(String errorCode, String detail) implements DispatchOutcome {
    }

    DispatchOutcome dispatch(UUID transferId, String payloadJson);
}
