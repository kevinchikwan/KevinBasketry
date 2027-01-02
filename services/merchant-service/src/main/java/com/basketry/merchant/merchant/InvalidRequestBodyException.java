package com.basketry.merchant.merchant;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 400: a request body that bean validation cannot catch: an unknown field,
 * a NUL character in a text, or for PATCH an empty body or an explicit null.
 */
public class InvalidRequestBodyException extends ErrorResponseException {

    public InvalidRequestBodyException(String detail) {
        super(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail), null);
    }

    /** Every broken rule in {@code violations}, and joined in {@code detail}, as in catalog-service. */
    InvalidRequestBodyException(List<String> violations) {
        this(String.join(" ", violations));
        getBody().setProperty("violations", violations);
    }
}
