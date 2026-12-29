package dev.mwirigi.switchsandbox.ledger;

import dev.mwirigi.switchsandbox.PostgresTestBase;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerConcurrencyIntegrationTest extends PostgresTestBase {

    @Test
    void preventsConcurrentOverdraftUnder10ParallelSubmissions() throws Exception {
        String apiKey = "sk_test_conc_" + UUID.randomUUID();
        UUID merchantId = createFundedMerchant("CONC", apiKey, CurrencyCode.USD, 100_000L);

        int threads = 10;
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                Callable<Integer> task = () -> {
                    startGate.await(5, TimeUnit.SECONDS);
                    ResponseEntity<String> res = http.post()
                            .uri("/v1/payments")
                            .header("X-API-Key", apiKey)
                            .header("Idempotency-Key", "idem-conc-" + idx + "-" + UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(Map.of(
                                    "amountMinor", 30_000L,
                                    "currency", "USD",
                                    "beneficiaryCode", "SYNTH-BANK-03",
                                    "beneficiaryAccount", "SYNTH-ACCT-8888",
                                    "reference", "REF-CONC-" + idx
                            ))
                            .exchange((req, r) -> ResponseEntity.status(r.getStatusCode())
                                    .body(new String(r.getBody().readAllBytes())));
                    return res.getStatusCode().value();
                };
                futures.add(pool.submit(task));
            }
            startGate.countDown();

            int accepted = 0;
            int insufficientFunds = 0;
            for (Future<Integer> future : futures) {
                int code = future.get(20, TimeUnit.SECONDS);
                if (code == HttpStatus.ACCEPTED.value()) {
                    accepted++;
                } else if (code == HttpStatus.UNPROCESSABLE_CONTENT.value()) {
                    insufficientFunds++;
                }
            }

            assertThat(accepted).isEqualTo(3);
            assertThat(insufficientFunds).isEqualTo(7);
        }

        // Balance must be exactly 100_000 - (3 * 30_000) = 10_000 (>= 0, zero overdraft)
        assertThat(ledgerService.getMerchantAvailableBalance(merchantId, CurrencyCode.USD)).isEqualTo(10_000L);
        assertThat(ledgerService.verifyAllJournalsBalanced()).isTrue();

        // Append-only RESTRICT protection: deleting a journal entry with postings is blocked by PostgreSQL
        UUID anyEntryId = jdbc.sql("SELECT id FROM journal_entries LIMIT 1").query(UUID.class).single();
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM journal_entries WHERE id = :id")
                .param("id", anyEntryId)
                .update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
