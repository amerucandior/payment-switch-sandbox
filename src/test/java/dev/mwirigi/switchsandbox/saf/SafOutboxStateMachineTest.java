package dev.mwirigi.switchsandbox.saf;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SafOutboxStateMachineTest {

    @ParameterizedTest
    @CsvSource({
            "PENDING, IN_PROGRESS",
            "RETRY_SCHEDULED, IN_PROGRESS",
            "IN_PROGRESS, DELIVERED",
            "IN_PROGRESS, FAILED_PERMANENT",
            "IN_PROGRESS, RETRY_SCHEDULED",
            "IN_PROGRESS, DEAD_LETTERED",
            "DEAD_LETTERED, PENDING"
    })
    void allowsDocumentedSafTransitions(SafOutboxStatus from, SafOutboxStatus to) {
        assertThat(SafOutboxStateMachine.canTransition(from, to)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING, DELIVERED",
            "PENDING, DEAD_LETTERED",
            "RETRY_SCHEDULED, DELIVERED",
            "DELIVERED, PENDING",
            "FAILED_PERMANENT, PENDING",
            "DEAD_LETTERED, DELIVERED"
    })
    void rejectsForbiddenSafTransitions(SafOutboxStatus from, SafOutboxStatus to) {
        assertThat(SafOutboxStateMachine.canTransition(from, to)).isFalse();
        assertThatThrownBy(() -> SafOutboxStateMachine.requireTransition(from, to))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.INVALID_STATE_TRANSITION);
    }
}
