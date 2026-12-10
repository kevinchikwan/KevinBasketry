package com.basketry.conversation.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.basketry.conversation.support.ConversationServiceTestBase;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * The thread table of V1 (DESIGN.md Section 2, conversation-service): the one
 * thread per order and merchant, and the CHECKs that hold what the application
 * always guarantees, so a bug that broke a rule fails loudly instead of
 * storing a thread that lies. Plain SQL, past the application, on H2 here and
 * on PostgreSQL in postgresTest. Each refusal names its constraint, so a row
 * refused for another reason cannot pass for it.
 */
class ThreadTableTests extends ConversationServiceTestBase {

    static final String REFERENCE = "ORD-ABCDEFGHIJKLMNOPQRST";

    private static final String INSERT = "INSERT INTO thread (id, order_reference, merchant_id, buyer_account_id,"
            + " status, message_count, created_at, last_message_at, resolved_at, version)"
            + " VALUES (nextval('thread_id_seq'), ?, ?, ?, ?, ?, TIMESTAMP WITH TIME ZONE '2027-01-01 00:00:00+00',"
            + " TIMESTAMP WITH TIME ZONE '2027-01-01 00:00:00+00', ?, 0)";

    private static final OffsetDateTime RESOLVED_AT = OffsetDateTime.of(2027, 1, 1, 1, 0, 0, 0, ZoneOffset.UTC);

    /**
     * Every edge the application stores, the database stores too: a new open
     * thread with one message, a resolved one with 500, every base32 character.
     * Mutations: {@code message_count BETWEEN 1 AND 499}; the base32 class
     * {@code [^A-Z2-6]}.
     */
    @Test
    void rowsAtEveryEdgeAreStored() {
        insert(REFERENCE, 3, 12, "OPEN", 1, null);
        insert("ORD-UVWXYZ234567ABCDEFGH", 3, 12, "RESOLVED", 500, RESOLVED_AT);
        insert(REFERENCE, 5, 12, "OPEN", 1, null);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM thread", Integer.class)).isEqualTo(3);
    }

    /**
     * Mutations: uq_thread_order_merchant dropped; made unique on
     * order_reference alone (a second merchant's thread refused); on
     * merchant_id alone.
     */
    @Test
    void oneThreadPerOrderAndMerchant() {
        insert(REFERENCE, 3, 12, "OPEN", 1, null);
        insert(REFERENCE, 5, 12, "OPEN", 1, null);
        insert("ORD-ABCDEFGHIJKLMNOPQRSA", 3, 12, "OPEN", 1, null);

        assertRefusedBy("uq_thread_order_merchant", REFERENCE, 3, 99, "OPEN", 1, null);
    }

    /**
     * order-service's form only: ORD- and 20 of A-Z and 2-7. Mutations: the NOT
     * REGEXP_LIKE dropped (lower case, 1, 8 and the newline pass); the prefix
     * check dropped (XRD- passes); the length check dropped (ORD-ABC passes).
     * Equivalent, not a gap: an anchored {@code REGEXP_LIKE(order_reference,
     * '^ORD-[A-Z2-7]{20}$')}, whose H2 {@code $} also matches before a final
     * newline: 20 characters and a newline are 25, which VARCHAR(24) refuses
     * first (aLongerReferenceDoesNotFitTheColumn).
     */
    @Test
    void aReferenceIsStoredOnlyInOrderServicesForm() {
        for (String reference : new String[] {"ORD-abcdefghijklmnopqrst", "ORD-ABCDEFGHIJKLMNOPQRS1",
                "ORD-ABCDEFGHIJKLMNOPQRS8", "XRD-ABCDEFGHIJKLMNOPQRST", "ORD-ABC", "ORD-ABCDEFGHIJKLMNOPQRS\n",
                "ORDXABCDEFGHIJKLMNOPQRST"}) {
            assertRefusedBy("ck_thread_order_reference", reference, 3, 12, "OPEN", 1, null);
        }
    }

    /**
     * The column holds exactly a reference: one more character, and a full
     * reference with a trailing newline (25 characters, the value an anchored
     * {@code $} on H2 would let through), are refused by the column. Mutation:
     * {@code VARCHAR(25)} (refused by the CHECK instead).
     */
    @Test
    void aLongerReferenceDoesNotFitTheColumn() {
        for (String reference : new String[] {REFERENCE + "A", REFERENCE + "\n"}) {
            assertThatThrownBy(() -> insert(reference, 3, 12, "OPEN", 1, null))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageNotContaining("ck_thread_order_reference");
        }
    }

    /** Mutations: {@code merchant_id >= 0}; {@code buyer_account_id >= 0}. */
    @Test
    void idsAreAboveZero() {
        assertRefusedBy("ck_thread_merchant_id", REFERENCE, 0, 12, "OPEN", 1, null);
        assertRefusedBy("ck_thread_buyer_account_id", REFERENCE, 3, 0, "OPEN", 1, null);
    }

    /** Mutation: ck_thread_status dropped. */
    @Test
    void onlyKnownStatusesAreStored() {
        assertRefusedBy("ck_thread_status", REFERENCE, 3, 12, "CLOSED", 1, null);
    }

    /**
     * resolved_at is set exactly while the thread is resolved: a resolve sets
     * it, the buyer message that reopens the thread clears it. Mutations: the
     * one-way {@code status <> 'RESOLVED' OR resolved_at IS NOT NULL} (an open
     * thread with a time passes); ck_thread_resolved_at dropped.
     */
    @Test
    void aResolvedTimeExactlyOnAResolvedThread() {
        assertRefusedBy("ck_thread_resolved_at", REFERENCE, 3, 12, "OPEN", 1, RESOLVED_AT);
        assertRefusedBy("ck_thread_resolved_at", REFERENCE, 3, 12, "RESOLVED", 1, null);
    }

    /**
     * A thread opens with its first message and holds at most 500 (409
     * THREAD_FULL). Mutations: {@code BETWEEN 0 AND 500}; {@code BETWEEN 1 AND 501}.
     */
    @Test
    void aThreadHoldsOneTo500Messages() {
        assertRefusedBy("ck_thread_message_count", REFERENCE, 3, 12, "OPEN", 0, null);
        assertRefusedBy("ck_thread_message_count", REFERENCE, 3, 12, "OPEN", 501, null);
    }

    void insert(String reference, long merchantId, long buyerAccountId, String status, int messageCount,
                OffsetDateTime resolvedAt) {
        jdbc.update(INSERT, reference, merchantId, buyerAccountId, status, messageCount, resolvedAt);
    }

    private void assertRefusedBy(String constraint, String reference, long merchantId, long buyerAccountId,
                                 String status, int messageCount, OffsetDateTime resolvedAt) {
        assertThatThrownBy(() -> insert(reference, merchantId, buyerAccountId, status, messageCount, resolvedAt))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining(constraint);
    }
}
