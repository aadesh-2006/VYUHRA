package com.vyuhra.core.common;

import org.springframework.http.HttpStatus;

/**
 * Base domain exception mapped uniformly to API_CONTRACTS.md Section 7 error payloads
 * by GlobalExceptionHandler without duplicating handler logic.
 */
public class DomainException extends RuntimeException {

    private final HttpStatus httpStatus;
    private final String errorCode;

    public DomainException(HttpStatus httpStatus, String errorCode, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public static DomainException userDisabled() {
        return new DomainException(HttpStatus.FORBIDDEN, "USER_DISABLED",
                "User account is disabled.");
    }

    public static DomainException userNotProvisioned() {
        return new DomainException(HttpStatus.FORBIDDEN, "USER_NOT_PROVISIONED",
                "Authenticated identity is not provisioned in VYUHRA.");
    }

    public static DomainException forbidden(String message) {
        return new DomainException(HttpStatus.FORBIDDEN, "FORBIDDEN", message);
    }

    public static DomainException notFound(String message) {
        return new DomainException(HttpStatus.NOT_FOUND, "NOT_FOUND", message);
    }

    public static DomainException conflict(String code, String message) {
        return new DomainException(HttpStatus.CONFLICT, code, message);
    }

    public static DomainException validationError(String message) {
        return new DomainException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", message);
    }
}
