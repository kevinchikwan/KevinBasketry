package com.basketry.identity.auth;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 400: a login email with a NUL character, which PostgreSQL cannot compare with
 * any stored text (it refused the query, a 500). The field is named, its value
 * never quoted; {@code violations} as in catalog-service's 400.
 */
public class InvalidLoginEmailException extends ErrorResponseException {

    private static final String VIOLATION = "email must not contain a NUL character.";

    public InvalidLoginEmailException() {
        super(HttpStatus.BAD_REQUEST, problem(), null);
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, VIOLATION);
        problem.setProperty("violations", List.of(VIOLATION));
        return problem;
    }
}
