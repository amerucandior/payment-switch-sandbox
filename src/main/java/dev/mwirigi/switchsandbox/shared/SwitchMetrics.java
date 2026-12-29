package dev.mwirigi.switchsandbox.shared;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Bounded-cardinality domain metrics exposed via /actuator/prometheus (NFR-04, AC-15).
 */
@Component
public class SwitchMetrics {

    private final MeterRegistry registry;
    private final Counter safDlqCounter;

    public SwitchMetrics(MeterRegistry registry, JdbcClient jdbc) {
        this.registry = registry;
        this.safDlqCounter = Counter.builder("switch_saf_dlq_total")
                .description("Total SAF outbox messages moved to DEAD_LETTERED after exhausting retries")
                .register(registry);

        for (String status : List.of("PENDING", "RETRY_SCHEDULED", "DEAD_LETTERED")) {
            Gauge.builder("switch_saf_outbox_depth", jdbc, client -> querySafDepth(client, status))
                    .description("Current SAF outbox row count by status")
                    .tag("status", status)
                    .register(registry);
        }
    }

    public void recordPaymentSubmitted(CurrencyCode currency, String outcome) {
        Counter.builder("switch_payments_submitted_total")
                .description("Merchant payment submissions by currency and outcome")
                .tag("currency", currency.name())
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordSafDispatch(String outcome) {
        Counter.builder("switch_saf_dispatches_total")
                .description("SAF outbound acquirer dispatches by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordSafDeadLettered() {
        safDlqCounter.increment();
    }

    public void recordCallback(String outcome) {
        Counter.builder("switch_callbacks_total")
                .description("Acquirer callback receipts by outcome")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void recordReconDiscrepancy(String type) {
        Counter.builder("switch_recon_discrepancies_total")
                .description("EOD clearing reconciliation discrepancies by classification type")
                .tag("type", type)
                .register(registry)
                .increment();
    }

    private static double querySafDepth(JdbcClient jdbc, String status) {
        try {
            Long count = jdbc.sql("SELECT COUNT(*) FROM saf_outbox_messages WHERE status = :status")
                    .param("status", status)
                    .query(Long.class)
                    .single();
            return count != null ? count.doubleValue() : 0.0;
        } catch (Exception ignored) {
            return 0.0;
        }
    }
}
