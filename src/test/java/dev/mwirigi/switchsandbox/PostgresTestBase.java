package dev.mwirigi.switchsandbox;

import com.github.f4b6a3.uuid.UuidCreator;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.mwirigi.switchsandbox.ledger.LedgerService;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.Money;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "switch.saf.enabled=false",
                "switch.saf.base-backoff-ms=10",
                "switch.saf.max-backoff-ms=50",
                "switch.seed.enabled=false"
        }
)
@ActiveProfiles("test")
public abstract class PostgresTestBase {

    protected static final String TEST_HMAC_SECRET =
            "synthetic-dev-hmac-secret-do-not-use-in-prod-0123456789abcdef";
    protected static final String TEST_CERT_FINGERPRINT = "SHA256:SYNTHETIC-ACQUIRER-CERT-FP-01";
    protected static final String TEST_CERT_SUBJECT = "CN=synthetic-acquirer.switch-sandbox.local";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
            .withDatabaseName("payment_switch_test")
            .withUsername("switch_test")
            .withPassword("switch_test_pass");

    protected static final WireMockServer WIREMOCK = new WireMockServer(
            WireMockConfiguration.options().dynamicPort()
    );

    protected static final Path TEST_DROP_DIR;

    static {
        POSTGRES.start();
        WIREMOCK.start();
        try {
            TEST_DROP_DIR = Files.createTempDirectory("switch-sftp-drop-test-");
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create temp SFTP drop dir", e);
        }
    }

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("switch.acquirer.base-url", () -> "http://localhost:" + WIREMOCK.port());
        registry.add("switch.reconciliation.drop-dir", () -> TEST_DROP_DIR.toAbsolutePath().toString());
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected LedgerService ledgerService;

    protected RestClient http;

    @BeforeEach
    void initBase() {
        WIREMOCK.resetAll();
        http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .requestFactory(new JdkClientHttpRequestFactory())
                .build();
        ensureSystemAccountsExist();
    }

    protected void ensureSystemAccountsExist() {
        for (CurrencyCode currency : CurrencyCode.values()) {
            ensureSystemAccount("CLEARING_SUSPENSE", currency, false);
            ensureSystemAccount("SETTLEMENT_CONTROL", currency, false);
            ensureSystemAccount("SYSTEM_FUNDING_CONTRA", currency, true);
        }
    }

    private void ensureSystemAccount(String type, CurrencyCode currency, boolean allowNegative) {
        Integer count = jdbc.sql("""
                SELECT COUNT(*) FROM ledger_accounts
                WHERE merchant_id IS NULL AND account_type = :type AND currency = :currency
                """)
                .param("type", type)
                .param("currency", currency.name())
                .query(Integer.class)
                .single();
        if (count == 0) {
            jdbc.sql("""
                    INSERT INTO ledger_accounts (id, merchant_id, account_type, currency, available_balance_minor, allow_negative)
                    VALUES (:id, NULL, :type, :currency, 0, :allowNegative)
                    """)
                    .param("id", UuidCreator.getTimeOrderedEpoch())
                    .param("type", type)
                    .param("currency", currency.name())
                    .param("allowNegative", allowNegative)
                    .update();
        }
    }

    protected UUID createFundedMerchant(String codePrefix, String rawApiKey, CurrencyCode currency, long initialBalanceMinor) {
        UUID merchantId = UuidCreator.getTimeOrderedEpoch();
        String uniqueCode = codePrefix + "-" + merchantId.toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO merchants (id, code, name, status)
                VALUES (:id, :code, :name, 'ACTIVE')
                """)
                .param("id", merchantId)
                .param("code", uniqueCode)
                .param("name", "Synthetic " + uniqueCode)
                .update();

        jdbc.sql("""
                INSERT INTO api_keys (id, merchant_id, role, key_prefix, key_sha256, active)
                VALUES (:id, :merchantId, 'MERCHANT', :prefix, :hash, TRUE)
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("merchantId", merchantId)
                .param("prefix", rawApiKey.substring(0, Math.min(12, rawApiKey.length())))
                .param("hash", Sha256Util.sha256Hex(rawApiKey))
                .update();

        for (CurrencyCode c : CurrencyCode.values()) {
            jdbc.sql("""
                    INSERT INTO ledger_accounts (id, merchant_id, account_type, currency, available_balance_minor, allow_negative)
                    VALUES (:id, :merchantId, 'MERCHANT_OPERATING', :currency, 0, FALSE)
                    """)
                    .param("id", UuidCreator.getTimeOrderedEpoch())
                    .param("merchantId", merchantId)
                    .param("currency", c.name())
                    .update();
        }

        if (initialBalanceMinor > 0) {
            ledgerService.postFunding(merchantId, new Money(initialBalanceMinor, currency), "Test funding " + uniqueCode);
        }
        return merchantId;
    }

    protected String createOperatorKey(String rawApiKey) {
        jdbc.sql("""
                INSERT INTO api_keys (id, merchant_id, role, key_prefix, key_sha256, active)
                VALUES (:id, NULL, 'OPERATOR', :prefix, :hash, TRUE)
                ON CONFLICT (key_sha256) DO NOTHING
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("prefix", rawApiKey.substring(0, Math.min(12, rawApiKey.length())))
                .param("hash", Sha256Util.sha256Hex(rawApiKey))
                .update();
        return rawApiKey;
    }
}
