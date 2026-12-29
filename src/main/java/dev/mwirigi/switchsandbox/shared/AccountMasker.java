package dev.mwirigi.switchsandbox.shared;

/**
 * Masks synthetic beneficiary account numbers so raw account values are never logged or echoed.
 */
public final class AccountMasker {

    private AccountMasker() {
    }

    public static String maskBeneficiaryAccount(String rawAccount) {
        if (rawAccount == null || rawAccount.isBlank()) {
            return "****";
        }
        String trimmed = rawAccount.trim();
        if (trimmed.length() <= 4) {
            return "****";
        }
        return "****" + trimmed.substring(trimmed.length() - 4);
    }
}
