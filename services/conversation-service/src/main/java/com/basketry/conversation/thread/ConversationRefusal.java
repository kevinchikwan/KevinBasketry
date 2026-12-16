package com.basketry.conversation.thread;

/**
 * Why a message is not stored, decided by conversation-service itself
 * (DESIGN.md Section 3, conversation-service, POST .../messages). Each carries
 * the code of its answer; the messages are fixed and never quote a request.
 */
public abstract sealed class ConversationRefusal extends RuntimeException {

    private final String code;

    ConversationRefusal(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** 404: the merchant has no thread here (a merchant never opens one). */
    public static final class ThreadNotFound extends ConversationRefusal {
        public ThreadNotFound() {
            super("THREAD_NOT_FOUND", "There is no such thread.");
        }
    }

    /**
     * 404: the order does not exist, is not the caller's, or its thread with
     * this merchant has another buyer: one answer, so nothing is learned.
     */
    public static final class OrderNotFound extends ConversationRefusal {
        public OrderNotFound() {
            super("ORDER_NOT_FOUND", "There is no such order.");
        }
    }

    /** 404: the order is the caller's, but this merchant has no line in it. */
    public static final class MerchantNotInOrder extends ConversationRefusal {
        public MerchantNotInOrder() {
            super("MERCHANT_NOT_IN_ORDER", "The merchant is not in this order.");
        }
    }

    /** 409: the thread has its 500 messages. */
    public static final class ThreadFull extends ConversationRefusal {
        public ThreadFull() {
            super("THREAD_FULL", "The thread has " + ConversationThread.MAX_MESSAGES + " messages.");
        }
    }
}
