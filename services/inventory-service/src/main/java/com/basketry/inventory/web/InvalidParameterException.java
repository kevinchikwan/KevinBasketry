package com.basketry.inventory.web;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 400: a query parameter that Spring's own validation lets through but the
 * query cannot take. Names the parameter and its rule, never its value;
 * {@code violations} as in catalog-service's 400.
 */
public class InvalidParameterException extends ErrorResponseException {

    private InvalidParameterException(String violation) {
        super(HttpStatus.BAD_REQUEST, problem(violation), null);
    }

    static InvalidParameterException page() {
        return new InvalidParameterException("page must be a whole number from 0 to " + StockController.MAX_PAGE + ".");
    }

    static InvalidParameterException productIds() {
        return new InvalidParameterException("productIds must be 1 to " + InternalStockController.MAX_PRODUCT_IDS
                + " positive product ids.");
    }

    private static ProblemDetail problem(String violation) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, violation);
        problem.setProperty("violations", List.of(violation));
        return problem;
    }
}
