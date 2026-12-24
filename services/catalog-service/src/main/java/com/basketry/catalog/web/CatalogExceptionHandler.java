package com.basketry.catalog.web;

import com.basketry.catalog.product.InvalidProductException;
import com.basketry.catalog.product.ProductBusyException;
import com.basketry.catalog.product.ProductNotOwnedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps the service's exceptions, which carry no HTTP types, to problem
 * details. A 503 that a client may need to tell apart carries a {@code code}.
 *
 * <p>An unexpected error is a 500 problem detail with no detail (DESIGN.md
 * Section 3, catalog-service), and only the exception's class is logged: never
 * its message or cause, which can hold the database's error text and so a whole
 * product row (RefusedRowAtDefaultLevelsTests). Without it the exception would
 * reach the servlet container, which logs it whole at ERROR.
 *
 * <p>Extending ResponseEntityExceptionHandler replaces Spring Boot's own
 * problem-detail handler, which is one with nothing overridden, so every answer
 * it gave stays the same: Spring's errors (a wrong content type, a wrong
 * method) and every ErrorResponseException of this service are more specific
 * than the catch-all.
 */
@RestControllerAdvice
class CatalogExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(CatalogExceptionHandler.class);

    /** 400 naming every broken field rule, in {@code violations}. */
    @ExceptionHandler(InvalidProductException.class)
    ProblemDetail invalid(InvalidProductException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("violations", e.getViolations());
        return problem;
    }

    /** Another merchant's product and a missing one alike (FR-M3). */
    @ExceptionHandler(ProductNotOwnedException.class)
    ProblemDetail notOwned(ProductNotOwnedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    /** The row lock stayed taken for more than 5 s; nothing was applied, and the client can retry. */
    @ExceptionHandler(ProductBusyException.class)
    ProblemDetail busy(ProductBusyException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        problem.setProperty("code", "PRODUCT_BUSY");
        return problem;
    }

    /** Anything else that reaches here: by class only, never its message or cause. */
    @ExceptionHandler(Exception.class)
    ProblemDetail anythingElse(Exception e) {
        log.error("Unexpected error: {}", e.getClass().getName());
        return ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
