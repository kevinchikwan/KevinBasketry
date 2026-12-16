package com.basketry.conversation.web;

import com.basketry.conversation.thread.ConversationThread;
import com.basketry.conversation.thread.MessageService.Sent;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * The 201 of a sent message (DESIGN.md Section 3, conversation-service): the
 * thread as it now is and the message's id, sender and time. The body is not
 * echoed, and nothing here holds it, so Spring's TRACE line of the answer
 * object cannot either.
 */
record SentMessage(ThreadView thread, MessageReceipt message) {

    static SentMessage of(Sent sent, boolean merchantCaller) {
        return new SentMessage(ThreadView.of(sent.thread(), merchantCaller),
                new MessageReceipt(sent.message().getId(), sent.message().getSenderType().name(),
                        sent.message().getSentAt()));
    }

    /**
     * A thread in every answer; {@code buyerAccountId} (never an email) only
     * when the caller is the merchant, as order-service's merchant view.
     */
    record ThreadView(String orderReference, long merchantId, String status, int messageCount, Instant createdAt,
                      Instant lastMessageAt, Instant resolvedAt,
                      @JsonInclude(JsonInclude.Include.NON_NULL) Long buyerAccountId) {

        static ThreadView of(ConversationThread thread, boolean merchantCaller) {
            return new ThreadView(thread.getOrderReference(), thread.getMerchantId(), thread.getStatus().name(),
                    thread.getMessageCount(), thread.getCreatedAt(), thread.getLastMessageAt(),
                    thread.getResolvedAt(), merchantCaller ? thread.getBuyerAccountId() : null);
        }
    }

    record MessageReceipt(long id, String senderType, Instant sentAt) {
    }
}
