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
import java.time.Instant;

/**
 * One message of a thread (DESIGN.md Section 2, conversation-service). Never
 * changed or deleted. Its id is taken while the thread's row is locked, so
 * within a thread the ids ascend in the order the messages were stored, which
 * a resolve's lastMessageId relies on (B3). The body is personal data:
 * {@link #toString()} never shows it.
 */
@Entity
@Table(name = "message")
public class Message {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "message_id")
    // V1's sequence is INCREMENT BY 1: one id per message, nothing reserved ahead.
    @SequenceGenerator(name = "message_id", sequenceName = "message_id_seq", allocationSize = 1)
    private Long id;

    @Column(updatable = false)
    private long threadId;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false)
    private SenderType senderType;

    @Column(updatable = false)
    private String body;

    @Column(updatable = false)
    private Instant sentAt;

    protected Message() {
    }

    public Message(long threadId, SenderType senderType, String body, Instant sentAt) {
        this.threadId = threadId;
        this.senderType = senderType;
        this.body = body;
        this.sentAt = sentAt;
    }

    public Long getId() {
        return id;
    }

    public long getThreadId() {
        return threadId;
    }

    public SenderType getSenderType() {
        return senderType;
    }

    public String getBody() {
        return body;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    @Override
    public String toString() {
        return "Message[id=" + id + ", threadId=" + threadId + ", senderType=" + senderType + ", body=***, sentAt="
                + sentAt + "]";
    }
}
