package dev.mwirigi.switchsandbox.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @ParameterizedTest
    @ValueSource(strings = {"KES", "USD", "EUR", "kes", " usd "})
    void acceptsPositiveMinorUnitsInAllowedCurrencies(String currency) {
        Money money = Money.of(1L, currency);
        assertThat(money.amountMinor()).isEqualTo(1L);
        assertThat(money.currency()).isIn(CurrencyCode.KES, CurrencyCode.USD, CurrencyCode.EUR);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L, -10000L})
    void rejectsNonPositiveAmounts(long invalidAmount) {
        assertThatThrownBy(() -> Money.of(invalidAmount, "KES"))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.VALIDATION_ERROR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"JPY", "GBP", "BTC", "", "   "})
    void rejectsUnsupportedCurrencies(String unsupported) {
        assertThatThrownBy(() -> Money.of(1000L, unsupported))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).reasonCode())
                .isEqualTo(ReasonCode.UNSUPPORTED_CURRENCY);
    }

    @Test
    void masksBeneficiaryAccountSafely() {
        assertThat(AccountMasker.maskBeneficiaryAccount("SYNTH-ACCT-0042")).isEqualTo("****0042");
        assertThat(AccountMasker.maskBeneficiaryAccount("1234")).isEqualTo("****");
        assertThat(AccountMasker.maskBeneficiaryAccount(null)).isEqualTo("****");
    }
}
