package dev.mwirigi.switchsandbox.shared;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Request-scoped accessor for the server-resolved AuthenticatedPrincipal and correlation ID.
 */
public final class PrincipalContext {

    public static final String PRINCIPAL_ATTRIBUTE = "switch.authenticatedPrincipal";
    public static final String REQUEST_ID_ATTRIBUTE = "switch.requestId";

    private PrincipalContext() {
    }

    public static AuthenticatedPrincipal requirePrincipal(HttpServletRequest request) {
        Object value = request.getAttribute(PRINCIPAL_ATTRIBUTE);
        if (value instanceof AuthenticatedPrincipal principal) {
            return principal;
        }
        throw DomainException.unauthorized(
                ReasonCode.AUTHENTICATION_REQUIRED,
                "Missing valid authentication credentials."
        );
    }

    public static String requestId(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ID_ATTRIBUTE);
        return value instanceof String s ? s : "";
    }
}
