package dev.mwirigi.switchsandbox.saf;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;

import java.util.EnumSet;
import java.util.Set;

/**
 * Pure Store-and-Forward (SAF) outbox state machine matching docs/architecture/state-lifecycles.md.
 */
public final class SafOutboxStateMachine {

    private SafOutboxStateMachine() {
    }

    public static Set<SafOutboxStatus> allowedTargets(SafOutboxStatus from) {
        return switch (from) {
            case PENDING, RETRY_SCHEDULED -> EnumSet.of(SafOutboxStatus.IN_PROGRESS);
            case IN_PROGRESS -> EnumSet.of(
                    SafOutboxStatus.DELIVERED,
                    SafOutboxStatus.FAILED_PERMANENT,
                    SafOutboxStatus.RETRY_SCHEDULED,
                    SafOutboxStatus.DEAD_LETTERED
            );
            case DEAD_LETTERED -> EnumSet.of(SafOutboxStatus.PENDING);
            case DELIVERED, FAILED_PERMANENT -> EnumSet.noneOf(SafOutboxStatus.class);
        };
    }

    public static boolean canTransition(SafOutboxStatus from, SafOutboxStatus to) {
        return allowedTargets(from).contains(to);
    }

    public static void requireTransition(SafOutboxStatus from, SafOutboxStatus to) {
        if (!canTransition(from, to)) {
            throw DomainException.conflict(
                    ReasonCode.INVALID_STATE_TRANSITION,
                    "Illegal SafOutboxMessage transition from " + from + " to " + to + "."
            );
        }
    }
}
