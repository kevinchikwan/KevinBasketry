package com.basketry.identity.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * An unexpected error as a 500 problem detail with no detail (DESIGN.md
 * Section 3, identity-service), and only the exception's class is logged:
 * never its message or cause, which can hold the database's error text and so
 * an email, or a whole account row with its password hash
 * (RefusedRowAtDefaultLevelsTests). Without it the exception would reach the
 * servlet container, which logs it whole at ERROR.
 *
 * <p>Extending ResponseEntityExceptionHandler replaces Spring Boot's own
 * problem-detail handler, which is one with nothing overridden, so every answer
 * it gave stays the same: Spring's errors (a wrong content type, a wrong
 * method) and every ErrorResponseException of this service
 * (EmailAlreadyRegisteredException, InvalidCredentialsException,
 * AccountNotFoundException ...) are more specific than the
 * catch-all, so they keep their own answer.
 */
@RestControllerAdvice
class IdentityExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(IdentityExceptionHandler.class);

    /** Anything else that reaches here: by class only, never its message or cause. */
    @ExceptionHandler(Exception.class)
    ProblemDetail anythingElse(Exception e) {
        log.error("Unexpected error: {}", e.getClass().getName());
        return ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
