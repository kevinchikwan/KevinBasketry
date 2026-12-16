package com.basketry.conversation.web;

import java.util.List;

/**
 * The web layer's own refusals (DESIGN.md Section 3, conversation-service).
 * Every message is fixed and never quotes the request.
 */
final class WebExceptions {

    private WebExceptions() {
    }

    /** 403, decided from the token alone, before the body is read. */
    static final class Forbidden extends RuntimeException {
        Forbidden(String message) {
            super(message);
        }
    }

    /** 415: not application/json (or +json) in UTF-8. */
    static final class UnsupportedMediaType extends RuntimeException {
        UnsupportedMediaType() {
            super("The body must be application/json in UTF-8.");
        }
    }

    /** 413 BODY_TOO_LARGE, by the bytes read. */
    static final class BodyTooLarge extends RuntimeException {
        static final String CODE = "BODY_TOO_LARGE";

        BodyTooLarge() {
            super("The body is larger than 32 KB.");
        }
    }

    /** 400 naming every broken rule of the path and the body at once. */
    static final class InvalidRequest extends RuntimeException {
        private final List<String> violations;

        InvalidRequest(List<String> violations) {
            super("The message breaks " + violations.size() + " rule(s).");
            this.violations = List.copyOf(violations);
        }

        List<String> violations() {
            return violations;
        }
    }

    /**
     * Anything the service did not expect (a database error, a bug). It keeps
     * only the original exception's class, never its message or its cause:
     * a database error's text can quote the failing row, a message body
     * included (PostgreSQL's "Failing row contains"), and Spring logs a
     * resolved exception, message included, at DEBUG.
     */
    static final class UnexpectedFailure extends RuntimeException {
        UnexpectedFailure(Throwable unexpected) {
            super(unexpected.getClass().getName(), null, false, false);
        }
    }
}
