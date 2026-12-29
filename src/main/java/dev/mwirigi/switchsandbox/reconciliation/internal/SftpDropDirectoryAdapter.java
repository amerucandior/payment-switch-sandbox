package dev.mwirigi.switchsandbox.reconciliation.internal;

import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Path-confined local SFTP-drop directory reader (TB-6, OQ-D2).
 * Rejects path separators and traversal segments before touching the filesystem.
 */
@Component
class SftpDropDirectoryAdapter {

    private final Path dropRoot;
    private final long maxFileBytes;

    SftpDropDirectoryAdapter(SwitchProperties properties) {
        this.dropRoot = Path.of(properties.reconciliation().dropDir()).toAbsolutePath().normalize();
        this.maxFileBytes = properties.reconciliation().maxFileBytes();
    }

    byte[] readConfinedFile(String fileName) {
        if (fileName == null || fileName.isBlank()
                || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            throw DomainException.unprocessable(
                    ReasonCode.INVALID_CLEARING_FILE,
                    "Clearing file name must be a plain filename without path traversal segments."
            );
        }

        Path candidate = dropRoot.resolve(fileName.trim()).normalize();
        if (!candidate.startsWith(dropRoot) || !candidate.getParent().equals(dropRoot)) {
            throw DomainException.unprocessable(
                    ReasonCode.INVALID_CLEARING_FILE,
                    "Clearing file path escapes configured drop directory."
            );
        }
        if (!Files.exists(candidate) || !Files.isRegularFile(candidate)) {
            throw DomainException.notFound(
                    ReasonCode.CLEARING_FILE_NOT_FOUND,
                    "Clearing file '" + fileName + "' was not found in drop directory."
            );
        }

        try {
            Path realRoot = dropRoot.toRealPath();
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot) || !realCandidate.getParent().equals(realRoot)) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Clearing file real path escapes configured drop directory."
                );
            }
            long size = Files.size(realCandidate);
            if (size > maxFileBytes) {
                throw DomainException.unprocessable(
                        ReasonCode.INVALID_CLEARING_FILE,
                        "Clearing CSV exceeds maximum allowed size."
                );
            }
            return Files.readAllBytes(realCandidate);
        } catch (IOException ex) {
            throw DomainException.unprocessable(
                    ReasonCode.INVALID_CLEARING_FILE,
                    "Unable to read clearing file '" + fileName + "'."
            );
        }
    }
}
