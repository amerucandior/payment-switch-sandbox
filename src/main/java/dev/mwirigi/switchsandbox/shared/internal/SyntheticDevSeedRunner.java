package dev.mwirigi.switchsandbox.shared.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Idempotent local/Compose synthetic seed runner (active ONLY when switch.seed.enabled=true).
 * Creates deterministic synthetic merchants, API keys, system control accounts, and balanced initial funding.
 */
@Component
@ConditionalOnProperty(prefix = "switch.seed", name = "enabled", havingValue = "true")
class SyntheticDevSeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SyntheticDevSeedRunner.class);

    public static final UUID MERCHANT_ALPHA_ID = UUID.fromString("11111111-1111-7111-8111-111111111111");
    public static final UUID MERCHANT_BETA_ID = UUID.fromString("22222222-2222-7222-8222-222222222222");
    public static final String MERCHANT_ALPHA_KEY = "sk_synth_merchant_alpha_local_dev";
    public static final String MERCHANT_BETA_KEY = "sk_synth_merchant_beta_local_dev";
    public static final String OPERATOR_KEY = "sk_synth_operator_local_dev";

    private static final long INITIAL_FUNDING_MINOR = 500_000_000_000L; // 5B minor units for k6 load runs

    private final JdbcClient jdbc;

    SyntheticDevSeedRunner(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seedSystemControlAccounts();
        seedMerchant(MERCHANT_ALPHA_ID, "SYNTH-MERCH-ALPHA", "Synthetic Merchant Alpha", MERCHANT_ALPHA_KEY);
        seedMerchant(MERCHANT_BETA_ID, "SYNTH-MERCH-BETA", "Synthetic Merchant Beta", MERCHANT_BETA_KEY);
        seedOperatorKey(OPERATOR_KEY);
        log.info("Synthetic dev seed verified (merchants=2, currencies=KES/USD/EUR)");
    }

    private void seedSystemControlAccounts() {
        for (CurrencyCode currency : CurrencyCode.values()) {
            ensureSystemAccount("CLEARING_SUSPENSE", currency, false);
            ensureSystemAccount("SETTLEMENT_CONTROL", currency, false);
            ensureSystemAccount("SYSTEM_FUNDING_CONTRA", currency, true);
        }
    }

    private UUID ensureSystemAccount(String accountType, CurrencyCode currency, boolean allowNegative) {
        UUID existing = jdbc.sql("""
                SELECT id FROM ledger_accounts
                WHERE merchant_id IS NULL AND account_type = :type AND currency = :currency
                """)
                .param("type", accountType)
                .param("currency", currency.name())
                .query(UUID.class)
                .optional()
                .orElse(null);
        if (existing != null) {
            return existing;
        }
        UUID id = UuidCreator.getTimeOrderedEpoch();
        jdbc.sql("""
                INSERT INTO ledger_accounts (id, merchant_id, account_type, currency, available_balance_minor, allow_negative)
                VALUES (:id, NULL, :type, :currency, 0, :allowNegative)
                """)
                .param("id", id)
                .param("type", accountType)
                .param("currency", currency.name())
                .param("allowNegative", allowNegative)
                .update();
        return id;
    }

    private void seedMerchant(UUID merchantId, String code, String name, String rawApiKey) {
        jdbc.sql("""
                INSERT INTO merchants (id, code, name, status)
                VALUES (:id, :code, :name, 'ACTIVE')
                ON CONFLICT (id) DO NOTHING
                """)
                .param("id", merchantId)
                .param("code", code)
                .param("name", name)
                .update();

        String keyHash = Sha256Util.sha256Hex(rawApiKey);
        jdbc.sql("""
                INSERT INTO api_keys (id, merchant_id, role, key_prefix, key_sha256, active)
                VALUES (:id, :merchantId, 'MERCHANT', :prefix, :hash, TRUE)
                ON CONFLICT (key_sha256) DO NOTHING
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("merchantId", merchantId)
                .param("prefix", rawApiKey.substring(0, 12))
                .param("hash", keyHash)
                .update();

        for (CurrencyCode currency : CurrencyCode.values()) {
            UUID existingAccount = jdbc.sql("""
                    SELECT id FROM ledger_accounts
                    WHERE merchant_id = :merchantId AND account_type = 'MERCHANT_OPERATING' AND currency = :currency
                    """)
                    .param("merchantId", merchantId)
                    .param("currency", currency.name())
                    .query(UUID.class)
                    .optional()
                    .orElse(null);
            if (existingAccount == null) {
                UUID merchantAccId = UuidCreator.getTimeOrderedEpoch();
                jdbc.sql("""
                        INSERT INTO ledger_accounts (id, merchant_id, account_type, currency, available_balance_minor, allow_negative)
                        VALUES (:id, :merchantId, 'MERCHANT_OPERATING', :currency, :balance, FALSE)
                        """)
                        .param("id", merchantAccId)
                        .param("merchantId", merchantId)
                        .param("currency", currency.name())
                        .param("balance", INITIAL_FUNDING_MINOR)
                        .update();

                UUID fundingContraId = ensureSystemAccount("SYSTEM_FUNDING_CONTRA", currency, true);
                jdbc.sql("""
                        UPDATE ledger_accounts
                        SET available_balance_minor = available_balance_minor - :amount, updated_at = NOW()
                        WHERE id = :id
                        """)
                        .param("amount", INITIAL_FUNDING_MINOR)
                        .param("id", fundingContraId)
                        .update();

                UUID entryId = UuidCreator.getTimeOrderedEpoch();
                jdbc.sql("""
                        INSERT INTO journal_entries (id, transfer_id, entry_type, currency, description)
                        VALUES (:id, NULL, 'FUNDING', :currency, :desc)
                        """)
                        .param("id", entryId)
                        .param("currency", currency.name())
                        .param("desc", "Synthetic initial funding for " + code)
                        .update();

                jdbc.sql("""
                        INSERT INTO ledger_postings (id, journal_entry_id, ledger_account_id, direction, amount_minor)
                        VALUES (:id1, :entryId, :contraId, 'DEBIT', :amount),
                               (:id2, :entryId, :merchantAccId, 'CREDIT', :amount)
                        """)
                        .param("id1", UuidCreator.getTimeOrderedEpoch())
                        .param("id2", UuidCreator.getTimeOrderedEpoch())
                        .param("entryId", entryId)
                        .param("contraId", fundingContraId)
                        .param("merchantAccId", merchantAccId)
                        .param("amount", INITIAL_FUNDING_MINOR)
                        .update();
            }
        }
    }

    private void seedOperatorKey(String rawApiKey) {
        String keyHash = Sha256Util.sha256Hex(rawApiKey);
        jdbc.sql("""
                INSERT INTO api_keys (id, merchant_id, role, key_prefix, key_sha256, active)
                VALUES (:id, NULL, 'OPERATOR', :prefix, :hash, TRUE)
                ON CONFLICT (key_sha256) DO NOTHING
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("prefix", rawApiKey.substring(0, 12))
                .param("hash", keyHash)
                .update();
    }
}
