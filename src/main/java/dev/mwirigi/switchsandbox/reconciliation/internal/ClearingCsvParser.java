package dev.mwirigi.switchsandbox.reconciliation.internal;

import dev.mwirigi.switchsandbox.reconciliation.ParsedClearingRow;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Strict EOD clearing CSV parser.
 * Expected header: transfer_id,acquirer_reference,amount_minor,currency,external_status
 */
final class ClearingCsvParser {

    private static final String EXPECTED_HEADER =
            "transfer_id,acquirer_reference,amount_minor,currency,external_status";

    private ClearingCsvParser() {
    }

    static List<ParsedClearingRow> parse(byte[] rawBytes, long maxFileBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw DomainException.unprocessable(ReasonCode.INVALID_CLEARING_FILE, "Clearing CSV file is empty.");
        }
        if (rawBytes.length > maxFileBytes) {
            throw DomainException.unprocessable(
                    ReasonCode.INVALID_CLEARING_FILE,
                    "Clearing CSV exceeds maximum size limit of " + maxFileBytes + " bytes."
            );
        }

        String content = new String(rawBytes, StandardCharsets.UTF_8);
        String[] lines = content.split("\\r?\\n");
        if (lines.length == 0 || !EXPECTED_HEADER.equals(lines[0].trim().toLowerCase(Locale.ROOT))) {
            throw DomainException.unprocessable(
                    ReasonCode.INVALID_CLEARING_FILE,
                    "Clearing CSV must begin with header: " + EXPECTED_HEADER
            );
        }

        List<ParsedClearingRow> rows = new ArrayList<>();
        int dataRowNum = 0;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            dataRowNum++;
            String[] cols = line.split(",", -1);
            if (cols.length != 5) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Malformed CSV row " + dataRowNum + ": expected 5 columns, got " + cols.length + "."
                );
            }

            UUID transferId;
            try {
                transferId = UUID.fromString(cols[0].trim());
            } catch (IllegalArgumentException ex) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Malformed transfer_id UUID on CSV row " + dataRowNum + "."
                );
            }

            String acquirerRef = cols[1].trim();
            long amountMinor;
            try {
                amountMinor = Long.parseLong(cols[2].trim());
            } catch (NumberFormatException ex) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Invalid integer amount_minor on CSV row " + dataRowNum + "."
                );
            }
            if (amountMinor <= 0) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Non-positive amount_minor on CSV row " + dataRowNum + "."
                );
            }

            String currency = cols[3].trim().toUpperCase(Locale.ROOT);
            if (currency.length() != 3) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Invalid 3-letter currency code on CSV row " + dataRowNum + "."
                );
            }

            String externalStatus = cols[4].trim().toUpperCase(Locale.ROOT);
            if (externalStatus.isEmpty() || externalStatus.length() > 32) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Invalid external_status on CSV row " + dataRowNum + "."
                );
            }

            rows.add(new ParsedClearingRow(dataRowNum, transferId, acquirerRef, amountMinor, currency, externalStatus));
        }

        return List.copyOf(rows);
    }
}
