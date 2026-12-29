package dev.mwirigi.switchsandbox.reconciliation;

import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DiscrepancyClassifierTest {

    @Test
    void classifiesExactMatchAndAllFiveDiscrepancyTypes() {
        UUID tMatch = UUID.randomUUID();
        UUID tMissing = UUID.randomUUID();
        UUID tAmount = UUID.randomUUID();
        UUID tCurrency = UUID.randomUUID();
        UUID tStatus = UUID.randomUUID();
        UUID tReversedOkAbsent = UUID.randomUUID();
        UUID tOrphan = UUID.randomUUID();

        List<PaymentTransfer> internal = List.of(
                transfer(tMatch, 10_000L, CurrencyCode.KES, PaymentTransferStatus.SETTLED),
                transfer(tMissing, 20_000L, CurrencyCode.KES, PaymentTransferStatus.SETTLED),
                transfer(tAmount, 30_000L, CurrencyCode.USD, PaymentTransferStatus.SETTLED),
                transfer(tCurrency, 40_000L, CurrencyCode.EUR, PaymentTransferStatus.SETTLED),
                transfer(tStatus, 50_000L, CurrencyCode.KES, PaymentTransferStatus.FORWARDED),
                transfer(tReversedOkAbsent, 60_000L, CurrencyCode.KES, PaymentTransferStatus.REVERSED)
        );

        List<ParsedClearingRow> external = List.of(
                new ParsedClearingRow(1, tMatch, "ACQ-1", 10_000L, "KES", "SETTLED"),
                new ParsedClearingRow(2, tAmount, "ACQ-2", 30_001L, "USD", "SETTLED"),
                new ParsedClearingRow(3, tCurrency, "ACQ-3", 40_000L, "USD", "SETTLED"),
                new ParsedClearingRow(4, tStatus, "ACQ-4", 50_000L, "KES", "SETTLED"),
                new ParsedClearingRow(5, tOrphan, "ACQ-5", 99_999L, "KES", "SETTLED")
        );

        DiscrepancyClassifier.ClassificationResult result = DiscrepancyClassifier.classify(internal, external);

        assertThat(result.matchedCount()).isEqualTo(1);
        assertThat(result.discrepancies())
                .extracting(DiscrepancyClassifier.ClassifiedDiscrepancy::type)
                .containsExactlyInAnyOrder(
                        DiscrepancyType.MISSING_DOWNSTREAM,
                        DiscrepancyType.ORPHAN_DOWNSTREAM,
                        DiscrepancyType.AMOUNT_MISMATCH,
                        DiscrepancyType.CURRENCY_MISMATCH,
                        DiscrepancyType.STATUS_MISMATCH
                );
    }

    private PaymentTransfer transfer(UUID id, long amount, CurrencyCode currency, PaymentTransferStatus status) {
        Instant now = Instant.now();
        return new PaymentTransfer(
                id, UUID.randomUUID(), amount, currency, status,
                "SYNTH-BANK", "****1234", "REF", "ACQ-REF", null, 1L, now, now
        );
    }
}
