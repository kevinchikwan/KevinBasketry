package com.basketry.conversation.order;

/**
 * What order-service's answer means for opening a thread, when it is not the
 * order's merchants (DESIGN.md Section 3, conversation-service, order-service
 * client). The messages are fixed: none quotes order-service's answer.
 */
public abstract sealed class OrderLookupException extends RuntimeException {

    OrderLookupException(String message) {
        super(message);
    }

    /** 404: the order does not exist or is not the caller's (404 ORDER_NOT_FOUND). */
    public static final class OrderNotFound extends OrderLookupException {
        public OrderNotFound() {
            super("order-service has no such order for the caller");
        }
    }

    /** 401: the token was refused by order-service, typically because it expired in between (a 401). */
    public static final class TokenRefused extends OrderLookupException {
        public TokenRefused() {
            super("order-service refused the token");
        }
    }

    /** Anything else: no answer opening can use (503 ORDER_UNAVAILABLE); nothing is stored. */
    public static final class OrderUnavailable extends OrderLookupException {
        public OrderUnavailable() {
            super("order-service gave no answer a thread can be opened with");
        }
    }
}
