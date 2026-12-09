package com.basketry.conversation.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.basketry.conversation.support.ConversationServiceTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * The message table of V1 (DESIGN.md Section 2, conversation-service). The
 * body's rules (1 to 2,000 code points after stripping, no NUL, no unpaired
 * surrogate, no control character but tab, line feed and carriage return) are
 * the application's (B2): the column only refuses an empty body and holds
 * 4,000, which is UTF-16 units on H2 and characters on PostgreSQL, so 2,000
 * code points always fit on both. Plain SQL, on H2 here and on PostgreSQL in
 * postgresTest.
 */
class MessageTableTests extends ConversationServiceTestBase {

    private static final String INSERT = "INSERT INTO message (id, thread_id, sender_type, body, sent_at)"
            + " VALUES (nextval('message_id_seq'), ?, ?, ?, TIMESTAMP WITH TIME ZONE '2027-01-01 00:00:00+00')";

    /** Outside the Basic Multilingual Plane: two UTF-16 units, one code point. */
    private static final String GRINNING_FACE = new String(Character.toChars(0x1F600));

    private long threadId;

    @BeforeEach
    void aThread() {
        jdbc.update("INSERT INTO thread (id, order_reference, merchant_id, buyer_account_id, status, message_count,"
                + " created_at, last_message_at, resolved_at, version) VALUES (nextval('thread_id_seq'), ?, 3, 12,"
                + " 'OPEN', 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, NULL, 0)", ThreadTableTests.REFERENCE);
        threadId = jdbc.queryForObject("SELECT id FROM thread", Long.class);
    }

    /**
     * The longest body the application accepts, 2,000 code points outside the
     * BMP (4,000 UTF-16 units), is stored whole on both databases, and so is a
     * one-character one, from either side. Mutation: the column
     * {@code VARCHAR(2000)} (refused on H2, which counts UTF-16 units).
     */
    @Test
    void theLongestAndShortestBodiesAreStoredWhole() {
        String longest = GRINNING_FACE.repeat(2000);
        insert(threadId, "BUYER", longest);
        insert(threadId, "MERCHANT", "k");

        assertThat(jdbc.queryForObject("SELECT body FROM message WHERE sender_type = 'BUYER'", String.class))
                .isEqualTo(longest);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM message", Integer.class)).isEqualTo(2);
    }

    /** Mutation: the column {@code VARCHAR(8000)}. */
    @Test
    void aBodyOverTheColumnIsRefused() {
        assertThatThrownBy(() -> insert(threadId, "BUYER", "x".repeat(4001)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** Mutation: ck_message_body dropped. */
    @Test
    void anEmptyBodyIsRefused() {
        assertRefusedBy("ck_message_body", threadId, "BUYER", "");
    }

    /** Mutation: ck_message_sender_type dropped. */
    @Test
    void onlyBuyersAndMerchantsSend() {
        assertRefusedBy("ck_message_sender_type", threadId, "ADMIN", "hello");
    }

    /** Mutation: fk_message_thread dropped. */
    @Test
    void aMessageBelongsToAThread() {
        assertRefusedBy("fk_message_thread", threadId + 1000, "BUYER", "hello");
    }

    private void insert(long thread, String senderType, String body) {
        jdbc.update(INSERT, thread, senderType, body);
    }

    private void assertRefusedBy(String constraint, long thread, String senderType, String body) {
        assertThatThrownBy(() -> insert(thread, senderType, body))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining(constraint);
    }
}
