package dev.mwirigi.switchsandbox.reconciliation;

import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure EOD clearing discrepancy classifier (BR-13, AC-14).
 */
public final class DiscrepancyClassifier {

    public record ClassifiedDiscrepancy(
            UUID transferId,
            String acquirerReference,
            DiscrepancyType type,
            Long expectedAmountMinor,
            Long actualAmountMinor,
            String expectedCurrency,
            String actualCurrency,
            String detail
    ) {
    }

    public record ClassificationResult(
            int matchedCount,
            List<ClassifiedDiscrepancy> discrepancies
    ) {
    }

    private DiscrepancyClassifier() {
    }

    public static ClassificationResult classify(
            List<PaymentTransfer> internalTransfers,
            List<ParsedClearingRow> externalRows
    ) {
        Map<UUID, PaymentTransfer> byId = new HashMap<>();
        for (PaymentTransfer transfer : internalTransfers) {
            byId.put(transfer.id(), transfer);
        }

        Set<UUID> seenInternalIds = new HashSet<>();
        List<ClassifiedDiscrepancy> discrepancies = new ArrayList<>();
        int matched = 0;

        for (ParsedClearingRow row : externalRows) {
            PaymentTransfer internal = row.transferId() != null ? byId.get(row.transferId()) : null;
            if (internal == null) {
                discrepancies.add(new ClassifiedDiscrepancy(
                        null,
                        row.acquirerReference(),
                        DiscrepancyType.ORPHAN_DOWNSTREAM,
                        null,
                        row.amountMinor(),
                        null,
                        row.currency(),
                        "Row " + row.rowNumber() + ": downstream record references unknown transfer " + row.transferId()
                ));
                continue;
            }

            seenInternalIds.add(internal.id());
            boolean rowHasMismatch = false;

            if (!internal.currency().name().equalsIgnoreCase(row.currency())) {
                rowHasMismatch = true;
                discrepancies.add(new ClassifiedDiscrepancy(
                        internal.id(),
                        row.acquirerReference(),
                        DiscrepancyType.CURRENCY_MISMATCH,
                        internal.amountMinor(),
                        row.amountMinor(),
                        internal.currency().name(),
                        row.currency(),
                        "Row " + row.rowNumber() + ": internal currency " + internal.currency()
                                + " != external currency " + row.currency()
                ));
            } else if (internal.amountMinor() != row.amountMinor()) {
                rowHasMismatch = true;
                discrepancies.add(new ClassifiedDiscrepancy(
                        internal.id(),
                        row.acquirerReference(),
                        DiscrepancyType.AMOUNT_MISMATCH,
                        internal.amountMinor(),
                        row.amountMinor(),
                        internal.currency().name(),
                        row.currency(),
                        "Row " + row.rowNumber() + ": internal amount " + internal.amountMinor()
                                + " != external amount " + row.amountMinor()
                ));
            } else if (!internal.status().name().equalsIgnoreCase(row.externalStatus())) {
                rowHasMismatch = true;
                discrepancies.add(new ClassifiedDiscrepancy(
                        internal.id(),
                        row.acquirerReference(),
                        DiscrepancyType.STATUS_MISMATCH,
                        internal.amountMinor(),
                        row.amountMinor(),
                        internal.currency().name(),
                        row.currency(),
                        "Row " + row.rowNumber() + ": internal status " + internal.status()
                                + " != external status " + row.externalStatus()
                ));
            }

            if (!rowHasMismatch) {
                matched++;
            }
        }

        for (PaymentTransfer internal : internalTransfers) {
            if (requiresDownstreamClearing(internal.status()) && !seenInternalIds.contains(internal.id())) {
                discrepancies.add(new ClassifiedDiscrepancy(
                        internal.id(),
                        internal.acquirerReference(),
                        DiscrepancyType.MISSING_DOWNSTREAM,
                        internal.amountMinor(),
                        null,
                        internal.currency().name(),
                        null,
                        "Internal transfer " + internal.id() + " (" + internal.status()
                                + ") is missing from EOD clearing file."
                ));
            }
        }

        return new ClassificationResult(matched, List.copyOf(discrepancies));
    }

    private static boolean requiresDownstreamClearing(PaymentTransferStatus status) {
        return status == PaymentTransferStatus.SETTLED
                || status == PaymentTransferStatus.FORWARDED
                || status == PaymentTransferStatus.SUSPENSE_HOLD;
    }
}
