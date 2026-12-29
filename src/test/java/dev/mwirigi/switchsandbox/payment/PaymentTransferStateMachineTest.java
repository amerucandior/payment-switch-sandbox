package dev.mwirigi.switchsandbox.payment;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTransferStateMachineTest {

    @ParameterizedTest
    @CsvSource({
            "ACCEPTED, FORWARDED",
            "ACCEPTED, DECLINED",
            "ACCEPTED, SUSPENSE_HOLD",
            "FORWARDED, SETTLED",
            "FORWARDED, DECLINED",
            "FORWARDED, SUSPENSE_HOLD",
            "DECLINED, REVERSED",
            "SUSPENSE_HOLD, SETTLED",
            "SUSPENSE_HOLD, REVERSED"
    })
    void allowsEveryDocumentedStateTransition(PaymentTransferStatus from, PaymentTransferStatus to) {
        assertThat(PaymentTransferStateMachine.canTransition(from, to)).isTrue();
        assertThatCode(() -> PaymentTransferStateMachine.requireTransition(from, to))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
            "ACCEPTED, SETTLED",
            "ACCEPTED, REVERSED",
            "FORWARDED, ACCEPTED",
            "FORWARDED, REVERSED",
            "DECLINED, SETTLED",
            "DECLINED, FORWARDED",
            "DECLINED, SUSPENSE_HOLD",
            "SUSPENSE_HOLD, ACCEPTED",
            "SUSPENSE_HOLD, FORWARDED",
            "SETTLED, DECLINED",
            "SETTLED, REVERSED",
            "SETTLED, SUSPENSE_HOLD",
            "REVERSED, SETTLED",
            "REVERSED, FORWARDED"
    })
    void blocksForbiddenTransitionsWith409Conflict(PaymentTransferStatus from, PaymentTransferStatus to) {
        assertThat(PaymentTransferStateMachine.canTransition(from, to)).isFalse();
        assertThatThrownBy(() -> PaymentTransferStateMachine.requireTransition(from, to))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.INVALID_STATE_TRANSITION);
    }

    @Test
    void identifiesTerminalStates() {
        assertThat(PaymentTransferStateMachine.isTerminal(PaymentTransferStatus.SETTLED)).isTrue();
        assertThat(PaymentTransferStateMachine.isTerminal(PaymentTransferStatus.REVERSED)).isTrue();
        assertThat(PaymentTransferStateMachine.isTerminal(PaymentTransferStatus.SUSPENSE_HOLD)).isFalse();
    }
}
