package com.basketry.conversation.web;

import com.basketry.conversation.auth.TokenCapabilities.InvalidTokenSubjectException;
import com.basketry.conversation.order.OrderLookupException;
import com.basketry.conversation.order.OrderLookupException.OrderNotFound;
import com.basketry.conversation.order.OrderLookupException.TokenRefused;
import com.basketry.conversation.thread.ConversationRefusal;
import com.basketry.conversation.thread.ConversationRefusal.ThreadFull;
import com.basketry.conversation.web.WebExceptions.BodyTooLarge;
import com.basketry.conversation.web.WebExceptions.Forbidden;
import com.basketry.conversation.web.WebExceptions.InvalidRequest;
import com.basketry.conversation.web.WebExceptions.UnexpectedFailure;
import com.basketry.conversation.web.WebExceptions.UnsupportedMediaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Every answer but a 201 as a problem detail (DESIGN.md Section 3,
 * conversation-service). A 404, 409, 413 or 503 a client may need to tell
 * apart carries a {@code code}. No detail ever quotes a value from the request.
 * Extending ResponseEntityExceptionHandler replaces Spring Boot's own
 * problem-detail handler, so Spring's errors (a wrong method, no such path)
 * are problem details too.
 *
 * <p>An unexpected error is a 500 with no detail, and only the exception's
 * class is logged: never its message or cause, which can hold a database's
 * error text and so a message body.
 */
@RestControllerAdvice
class ConversationExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ConversationExceptionHandler.class);

    /** identity-service never issues such a token, and order-service refused it: both are an invalid token. */
    @ExceptionHandler({InvalidTokenSubjectException.class, TokenRefused.class})
    ResponseEntity<ProblemDetail> invalidToken(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "The token is not valid."));
    }

    @ExceptionHandler(Forbidden.class)
    ProblemDetail forbidden(Forbidden e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler(UnsupportedMediaType.class)
    ProblemDetail unsupported(UnsupportedMediaType e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNSUPPORTED_MEDIA_TYPE, e.getMessage());
    }

    /** The rest of the body is not read: the client may not send it, so the connection is closed. */
    @ExceptionHandler(BodyTooLarge.class)
    ResponseEntity<ProblemDetail> tooLarge(BodyTooLarge e) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .header(HttpHeaders.CONNECTION, "close")
                .body(coded(HttpStatus.CONTENT_TOO_LARGE, e.getMessage(), BodyTooLarge.CODE));
    }

    @ExceptionHandler(InvalidRequest.class)
    ProblemDetail invalid(InvalidRequest e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("violations", e.violations());
        return problem;
    }

    /** 404 THREAD_NOT_FOUND, ORDER_NOT_FOUND, MERCHANT_NOT_IN_ORDER; 409 THREAD_FULL. */
    @ExceptionHandler(ConversationRefusal.class)
    ProblemDetail refused(ConversationRefusal e) {
        HttpStatus status = e instanceof ThreadFull ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND;
        return coded(status, e.getMessage(), e.code());
    }

    /** order-service's 404: the same ORDER_NOT_FOUND as a thread with another buyer. */
    @ExceptionHandler(OrderNotFound.class)
    ProblemDetail orderNotFound(OrderNotFound e) {
        ConversationRefusal same = new ConversationRefusal.OrderNotFound();
        return coded(HttpStatus.NOT_FOUND, same.getMessage(), same.code());
    }

    /** 503 ORDER_UNAVAILABLE: OrderClient has logged why; nothing was stored. */
    @ExceptionHandler(OrderLookupException.OrderUnavailable.class)
    ProblemDetail orderUnavailable(OrderLookupException.OrderUnavailable e) {
        return coded(HttpStatus.SERVICE_UNAVAILABLE, "order-service cannot confirm the order. Try again shortly.",
                "ORDER_UNAVAILABLE");
    }

    /** Logged where it was caught (MessageController), by class only. */
    @ExceptionHandler(UnexpectedFailure.class)
    ProblemDetail unexpected(UnexpectedFailure e) {
        return ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /** Anything else that reaches here: by class only, never its message or cause. */
    @ExceptionHandler(Exception.class)
    ProblemDetail anythingElse(Exception e) {
        log.error("Unexpected error: {}", e.getClass().getName());
        return ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static ProblemDetail coded(HttpStatus status, String detail, String code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }
}
