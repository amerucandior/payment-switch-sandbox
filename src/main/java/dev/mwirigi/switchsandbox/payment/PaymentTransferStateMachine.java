package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;

import java.util.EnumSet;
import java.util.Set;

/**
 * Pure domain state machine matching docs/architecture/state-lifecycles.md (BR-09, BR-11, BR-14).
 */
public final class PaymentTransferStateMachine {

    private PaymentTransferStateMachine() {
    }

    public static Set<PaymentTransferStatus> allowedTargets(PaymentTransferStatus from) {
        return switch (from) {
            case ACCEPTED -> EnumSet.of(
                    PaymentTransferStatus.FORWARDED,
                    PaymentTransferStatus.DECLINED,
                    PaymentTransferStatus.SUSPENSE_HOLD
            );
            case FORWARDED -> EnumSet.of(
                    PaymentTransferStatus.SETTLED,
                    PaymentTransferStatus.DECLINED,
                    PaymentTransferStatus.SUSPENSE_HOLD
            );
            case DECLINED -> EnumSet.of(PaymentTransferStatus.REVERSED);
            case SUSPENSE_HOLD -> EnumSet.of(
                    PaymentTransferStatus.SETTLED,
                    PaymentTransferStatus.REVERSED
            );
            case SETTLED, REVERSED -> EnumSet.noneOf(PaymentTransferStatus.class);
        };
    }

    public static boolean canTransition(PaymentTransferStatus from, PaymentTransferStatus to) {
        return allowedTargets(from).contains(to);
    }

    public static void requireTransition(PaymentTransferStatus from, PaymentTransferStatus to) {
        if (!canTransition(from, to)) {
            throw DomainException.conflict(
                    ReasonCode.INVALID_STATE_TRANSITION,
                    "Illegal PaymentTransfer transition from " + from + " to " + to + "."
            );
        }
    }

    public static boolean isTerminal(PaymentTransferStatus status) {
        return status == PaymentTransferStatus.SETTLED || status == PaymentTransferStatus.REVERSED;
    }
}
