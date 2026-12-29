package dev.mwirigi.switchsandbox.saf;

import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;

import java.util.UUID;

/**
 * Deep module interface for Store-and-Forward worker execution and Clearing Operator DLQ operations.
 */
public interface SafDlqService {

    int processDueMessagesOnce();

    SafDlqPageView listDeadLetterMessages(AuthenticatedPrincipal principal, int limit, int offset);

    SafDlqItemView replayDeadLetterMessage(
            AuthenticatedPrincipal principal,
            UUID messageId,
            String operatorReason
    );
}
