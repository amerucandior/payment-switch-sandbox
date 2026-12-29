package dev.mwirigi.switchsandbox.shared;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.util.Optional;

/**
 * Fail-closed SHA-256 API key authentication and role authorization edge filter (TB-1, TB-2).
 * Callback endpoints (/v1/callbacks/**) are handled separately by CallbackSecurityVerifier (TB-3).
 */
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    public static final String API_KEY_HEADER = "X-API-Key";

    private final ApiKeyAuthenticator authenticator;
    private final ObjectMapper objectMapper;

    public ApiKeyAuthFilter(ApiKeyAuthenticator authenticator, ObjectMapper objectMapper) {
        this.authenticator = authenticator;
        this.objectMapper = objectMapper;
    }

    public interface ApiKeyAuthenticator {
        Optional<AuthenticatedPrincipal> authenticate(String rawApiKey);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) {
            return true;
        }
        return path.startsWith("/v1/callbacks/")
                || path.startsWith("/actuator/")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/swagger-ui");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path == null || !path.startsWith("/v1/")) {
            filterChain.doFilter(request, response);
            return;
        }

        String rawKey = request.getHeader(API_KEY_HEADER);
        if (rawKey == null || rawKey.isBlank()) {
            writeProblem(request, response, ReasonCode.AUTHENTICATION_REQUIRED,
                    "Header X-API-Key is required.");
            return;
        }

        Optional<AuthenticatedPrincipal> resolved = authenticator.authenticate(rawKey.trim());
        if (resolved.isEmpty()) {
            writeProblem(request, response, ReasonCode.INVALID_API_KEY,
                    "Provided API key is invalid or inactive.");
            return;
        }

        AuthenticatedPrincipal principal = resolved.get();
        if (path.startsWith("/v1/admin/") && principal.role() != ActorRole.OPERATOR) {
            writeProblem(request, response, ReasonCode.INSUFFICIENT_ROLE,
                    "Admin endpoints require OPERATOR role.");
            return;
        }
        if (path.startsWith("/v1/payments") && principal.role() != ActorRole.MERCHANT) {
            writeProblem(request, response, ReasonCode.INSUFFICIENT_ROLE,
                    "Merchant payment endpoints require MERCHANT role.");
            return;
        }

        request.setAttribute(PrincipalContext.PRINCIPAL_ATTRIBUTE, principal);
        filterChain.doFilter(request, response);
    }

    private void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            ReasonCode code,
            String detail
    ) throws IOException {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(code.httpStatus()), detail);
        pd.setType(URI.create(code.typeUri()));
        pd.setTitle(code.title());
        pd.setInstance(URI.create(request.getRequestURI()));
        pd.setProperty("reason_code", code.name());
        pd.setProperty("requestId", PrincipalContext.requestId(request));

        response.setStatus(code.httpStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), pd);
    }
}
