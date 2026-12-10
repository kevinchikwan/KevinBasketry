package com.basketry.conversation.thread;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import org.hibernate.jpa.SpecHints;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface ThreadRepository extends JpaRepository<ConversationThread, Long> {

    /**
     * How long the thread's row lock waits for another transaction before it
     * fails (PostgreSQL waits forever by default). A send holds it for one
     * insert and one update.
     */
    String LOCK_TIMEOUT_MILLIS = "5000";

    /**
     * Reads and locks the thread, first thing in every transaction that adds a
     * message (and B3's resolve): two sends on one thread are stored one after
     * the other, so the count, the 500 limit and the message ids stay in step.
     * Locks nothing when there is no thread yet; the unique constraint decides
     * between two first messages.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = SpecHints.HINT_SPEC_LOCK_TIMEOUT, value = LOCK_TIMEOUT_MILLIS))
    @Query("select t from ConversationThread t where t.orderReference = :orderReference"
            + " and t.merchantId = :merchantId")
    Optional<ConversationThread> findForUpdate(String orderReference, long merchantId);
}
