package dev.mwirigi.switchsandbox.shared;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.List;

/**
 * Centralized RFC 7807 ProblemDetail mapper guaranteeing zero SQL or stack-trace leakage (NFR-02).
 */
@RestControllerAdvice
public class ProblemDetailExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailExceptionHandler.class);

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ProblemDetail> handleDomainException(
            DomainException ex,
            HttpServletRequest request
    ) {
        ReasonCode code = ex.reasonCode();
        ProblemDetail pd = buildProblem(code, ex.getMessage(), request);
        if (!ex.violations().isEmpty()) {
            pd.setProperty("errors", ex.violations());
        }
        return ResponseEntity.status(code.httpStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException ex,
            HttpServletRequest request
    ) {
        List<DomainException.FieldViolation> errors = ex.getConstraintViolations().stream()
                .map(v -> new DomainException.FieldViolation(
                        v.getPropertyPath().toString(),
                        "CONSTRAINT_VIOLATION",
                        v.getMessage()))
                .toList();
        ProblemDetail pd = buildProblem(ReasonCode.VALIDATION_ERROR, "Request parameter validation failed.", request);
        pd.setProperty("errors", errors);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ProblemDetail> handleMissingHeader(
            MissingRequestHeaderException ex,
            HttpServletRequest request
    ) {
        ProblemDetail pd = buildProblem(
                ReasonCode.VALIDATION_ERROR,
                "Required header '" + ex.getHeaderName() + "' is missing.",
                request
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request
    ) {
        ProblemDetail pd = buildProblem(
                ReasonCode.VALIDATION_ERROR,
                "Parameter '" + ex.getName() + "' has an invalid format.",
                request
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @ExceptionHandler(DataAccessResourceFailureException.class)
    public ResponseEntity<ProblemDetail> handleDbUnavailable(
            DataAccessResourceFailureException ex,
            HttpServletRequest request
    ) {
        log.error("Database connectivity failure requestId={}", PrincipalContext.requestId(request), ex);
        ProblemDetail pd = buildProblem(
                ReasonCode.SERVICE_UNAVAILABLE,
                "Database is temporarily unavailable. Retry with the same Idempotency-Key.",
                request
        );
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(
            Exception ex,
            HttpServletRequest request
    ) {
        log.error("Unhandled exception requestId={}", PrincipalContext.requestId(request), ex);
        ProblemDetail pd = buildProblem(
                ReasonCode.INTERNAL_ERROR,
                "An unexpected internal error occurred.",
                request
        );
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {
        HttpServletRequest servletRequest = extractRequest(request);
        List<DomainException.FieldViolation> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> new DomainException.FieldViolation(
                        err.getField(),
                        err.getCode() != null ? err.getCode() : "INVALID",
                        err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid value"))
                .toList();
        ProblemDetail pd = buildProblem(ReasonCode.VALIDATION_ERROR, "Request body validation failed.", servletRequest);
        pd.setProperty("errors", errors);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {
        HttpServletRequest servletRequest = extractRequest(request);
        ProblemDetail pd = buildProblem(
                ReasonCode.VALIDATION_ERROR,
                "Malformed JSON request payload.",
                servletRequest
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    @Override
    protected ResponseEntity<Object> handleMissingServletRequestParameter(
            MissingServletRequestParameterException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {
        HttpServletRequest servletRequest = extractRequest(request);
        ProblemDetail pd = buildProblem(
                ReasonCode.VALIDATION_ERROR,
                "Missing required parameter '" + ex.getParameterName() + "'.",
                servletRequest
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    private ProblemDetail buildProblem(ReasonCode code, String detail, HttpServletRequest request) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(code.httpStatus()), detail);
        pd.setType(URI.create(code.typeUri()));
        pd.setTitle(code.title());
        if (request != null) {
            pd.setInstance(URI.create(request.getRequestURI()));
            pd.setProperty("requestId", PrincipalContext.requestId(request));
        }
        pd.setProperty("reason_code", code.name());
        return pd;
    }

    private HttpServletRequest extractRequest(WebRequest request) {
        return request instanceof ServletWebRequest swr ? swr.getRequest() : null;
    }
}
