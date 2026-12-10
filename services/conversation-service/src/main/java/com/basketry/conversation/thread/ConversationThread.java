package com.basketry.conversation.thread;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * One buyer-merchant conversation on one order (DESIGN.md Section 2,
 * conversation-service): table thread, one per (order_reference,
 * merchant_id). It opens with its first message, so it never has fewer than
 * one; it holds at most {@value #MAX_MESSAGES}. The references never change;
 * status, the count, the times and the version do. Every change to it is made
 * under its row lock (ThreadRepository.findForUpdate).
 */
@Entity
@Table(name = "thread")
public class ConversationThread {

    /** 409 THREAD_FULL past this (the CHECK ck_thread_message_count holds it too). */
    public static final int MAX_MESSAGES = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "thread_id")
    // V1's sequence is INCREMENT BY 1: one id per thread, nothing reserved ahead.
    @SequenceGenerator(name = "thread_id", sequenceName = "thread_id_seq", allocationSize = 1)
    private Long id;

    @Column(updatable = false)
    private String orderReference;

    @Column(updatable = false)
    private long merchantId;

    @Column(updatable = false)
    private long buyerAccountId;

    @Enumerated(EnumType.STRING)
    private ThreadStatus status;

    private int messageCount;

    @Column(updatable = false)
    private Instant createdAt;

    private Instant lastMessageAt;

    private Instant resolvedAt;

    @Version
    private long version;

    protected ConversationThread() {
    }

    /**
     * A new OPEN thread with its first message, sent by the buyer at
     * {@code sentAt} (already truncated to what the database stores).
     */
    public static ConversationThread openedBy(String orderReference, long merchantId, long buyerAccountId,
                                              Instant sentAt) {
        ConversationThread thread = new ConversationThread();
        thread.orderReference = orderReference;
        thread.merchantId = merchantId;
        thread.buyerAccountId = buyerAccountId;
        thread.status = ThreadStatus.OPEN;
        thread.messageCount = 1;
        thread.createdAt = sentAt;
        thread.lastMessageAt = sentAt;
        return thread;
    }

    public boolean isFull() {
        return messageCount >= MAX_MESSAGES;
    }

    /**
     * Counts one more message. A buyer's message on a RESOLVED thread reopens
     * it; a merchant's leaves the status as it is.
     */
    public void messageAdded(SenderType sender, Instant sentAt) {
        if (isFull()) {
            throw new IllegalStateException("The thread is full");
        }
        messageCount++;
        lastMessageAt = sentAt;
        if (sender == SenderType.BUYER && status == ThreadStatus.RESOLVED) {
            status = ThreadStatus.OPEN;
            resolvedAt = null;
        }
    }

    public Long getId() {
        return id;
    }

    public String getOrderReference() {
        return orderReference;
    }

    public long getMerchantId() {
        return merchantId;
    }

    public long getBuyerAccountId() {
        return buyerAccountId;
    }

    public ThreadStatus getStatus() {
        return status;
    }

    public int getMessageCount() {
        return messageCount;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastMessageAt() {
        return lastMessageAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public long getVersion() {
        return version;
    }
}
