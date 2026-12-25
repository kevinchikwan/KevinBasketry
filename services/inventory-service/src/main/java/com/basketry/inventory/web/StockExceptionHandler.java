package com.basketry.inventory.web;

import com.basketry.inventory.stock.InvalidStockRequestException;
import com.basketry.inventory.stock.StockChangeRefusedException;
import com.basketry.inventory.stock.UnknownProductException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps the service's exceptions, which carry no HTTP types (the Kafka listener
 * meets the same ones and sends their records to a dead-letter topic), to
 * problem details:
 * an invalid command is 400, an unknown product 404 (only an admin can reach
 * it; everyone else gets 403 first), and every other refusal 409 with its
 * {@code code}.
 *
 * <p>An unexpected error is a 500 problem detail with no detail (DESIGN.md
 * Section 3, inventory-service), and only the exception's class is logged:
 * never its message or cause, which can hold the database's error text and so a
 * whole stock row (RefusedRowAtDefaultLevelsTests). Without it the exception
 * would reach the servlet container, which logs it whole at ERROR.
 *
 * <p>Extending ResponseEntityExceptionHandler replaces Spring Boot's own
 * problem-detail handler, which is one with nothing overridden, so every answer
 * it gave stays the same: Spring's errors (a wrong content type, a wrong
 * method) and every ErrorResponseException of this service are more specific
 * than the catch-all.
 */
@RestControllerAdvice
class StockExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(StockExceptionHandler.class);

    @ExceptionHandler(InvalidStockRequestException.class)
    ProblemDetail invalid(InvalidStockRequestException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(UnknownProductException.class)
    ProblemDetail unknown(UnknownProductException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(StockChangeRefusedException.class)
    ProblemDetail refused(StockChangeRefusedException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", e.code());
        return problem;
    }

    /** Anything else that reaches here: by class only, never its message or cause. */
    @ExceptionHandler(Exception.class)
    ProblemDetail anythingElse(Exception e) {
        log.error("Unexpected error: {}", e.getClass().getName());
        return ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
