package dev.mwirigi.switchsandbox.payment;

import java.util.UUID;

/**
 * Consumer-owned port allowing Payment Intake to enqueue a SAF outbox record inside its ACID transaction
 * without creating a circular Spring Modulith dependency on the saf module.
 */
public interface PaymentOutboxPort {

    void enqueueWithinCurrentTransaction(UUID transferId, String payloadJson);
}
