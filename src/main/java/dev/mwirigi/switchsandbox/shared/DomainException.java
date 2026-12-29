package dev.mwirigi.switchsandbox.shared;

import java.util.List;
import java.util.Objects;

/**
 * Pure domain exception carrying a stable ReasonCode and zero HTTP/SQL framework leakage.
 */
public class DomainException extends RuntimeException {

    private final ReasonCode reasonCode;
    private final List<FieldViolation> violations;

    public record FieldViolation(String field, String code, String message) {
    }

    public DomainException(ReasonCode reasonCode, String detail) {
        this(reasonCode, detail, List.of());
    }

    public DomainException(ReasonCode reasonCode, String detail, List<FieldViolation> violations) {
        super(detail);
        this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        this.violations = violations == null ? List.of() : List.copyOf(violations);
    }

    public ReasonCode reasonCode() {
        return reasonCode;
    }

    public List<FieldViolation> violations() {
        return violations;
    }

    public static DomainException badRequest(ReasonCode code, String detail) {
        return new DomainException(code, detail);
    }

    public static DomainException unauthorized(ReasonCode code, String detail) {
        return new DomainException(code, detail);
    }

    public static DomainException forbidden(String detail) {
        return new DomainException(ReasonCode.INSUFFICIENT_ROLE, detail);
    }

    public static DomainException notFound(ReasonCode code, String detail) {
        return new DomainException(code, detail);
    }

    public static DomainException conflict(ReasonCode code, String detail) {
        return new DomainException(code, detail);
    }

    public static DomainException unprocessable(ReasonCode code, String detail) {
        return new DomainException(code, detail);
    }
}
