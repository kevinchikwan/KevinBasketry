package com.basketry.conversation.thread;

import com.basketry.conversation.order.OrderClient;
import com.basketry.conversation.thread.ConversationRefusal.MerchantNotInOrder;
import com.basketry.conversation.thread.ConversationRefusal.OrderNotFound;
import com.basketry.conversation.thread.ConversationRefusal.ThreadFull;
import com.basketry.conversation.thread.ConversationRefusal.ThreadNotFound;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends a message (DESIGN.md Section 3, conversation-service, POST
 * .../messages; FR-B14, FR-M13). Every message is added under the thread's row
 * lock, in one transaction: the 500 limit, the message, the count, the last
 * message time and a buyer's reopen. A buyer's first message opens the thread
 * after order-service confirms the order is the caller's and has the
 * merchant; that call is made with no transaction open, so a slow
 * order-service holds no connection, and a refusal stores nothing.
 *
 * <p>Two first messages at once (two tabs) both call order-service and both
 * insert the thread: the unique constraint uq_thread_order_merchant lets one
 * in. The other's transaction is rolled back (PostgreSQL aborts it), and its
 * message is added to that thread in a new one, so both are stored.
 *
 * <p>The body is never logged.
 */
@Service
public class MessageService {

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);

    private final ThreadRepository threads;
    private final MessageRepository messages;
    private final OrderClient orders;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public MessageService(ThreadRepository threads, MessageRepository messages, OrderClient orders, Clock clock,
                          PlatformTransactionManager transactionManager) {
        this.threads = threads;
        this.messages = messages;
        this.orders = orders;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** The thread as it now is, and the message stored. */
    public record Sent(ConversationThread thread, Message message) {
    }

    /**
     * @param sender        MERCHANT when the token's merchantId is the path's, else BUYER
     * @param accountId     the token's sub
     * @param body          the body, already checked and stripped
     * @param authorization the caller's Authorization header, forwarded as it came if order-service is asked
     */
    public Sent send(String reference, long merchantId, SenderType sender, long accountId, String body,
                     String authorization) {
        Sent added = transaction.execute(status -> addToExisting(reference, merchantId, sender, accountId, body));
        if (added != null) {
            return added;
        }
        // Only a buyer gets here: a merchant's message on no thread is THREAD_NOT_FOUND.
        Set<Long> merchants = orders.merchantsOf(reference, authorization);
        if (!merchants.contains(merchantId)) {
            throw new MerchantNotInOrder();
        }
        try {
            return transaction.execute(status -> open(reference, merchantId, accountId, body));
        } catch (DataIntegrityViolationException refused) {
            // Another first message opened it at the same moment, or the insert broke another rule.
            Sent toTheOther = transaction.execute(status ->
                    addToExisting(reference, merchantId, SenderType.BUYER, accountId, body));
            if (toTheOther == null) {
                throw refused;
            }
            log.debug("A first message found its thread opened at the same moment; it was added to that thread");
            return toTheOther;
        }
    }

    /** In a transaction: under the thread's lock, or null when there is no thread and a buyer may open it. */
    private Sent addToExisting(String reference, long merchantId, SenderType sender, long accountId, String body) {
        Optional<ConversationThread> found = threads.findForUpdate(reference, merchantId);
        if (found.isEmpty()) {
            if (sender == SenderType.MERCHANT) {
                throw new ThreadNotFound();
            }
            return null;
        }
        ConversationThread thread = found.get();
        if (sender == SenderType.BUYER && thread.getBuyerAccountId() != accountId) {
            throw new OrderNotFound();
        }
        if (thread.isFull()) {
            throw new ThreadFull();
        }
        Instant sentAt = now();
        Message message = messages.save(new Message(thread.getId(), sender, body, sentAt));
        thread.messageAdded(sender, sentAt);
        threads.flush();
        log.debug("Message {} added to thread {} by the {}", message.getId(), thread.getId(), sender);
        return new Sent(thread, message);
    }

    /** In a transaction: the new thread and its first message. */
    private Sent open(String reference, long merchantId, long accountId, String body) {
        Instant sentAt = now();
        ConversationThread thread = threads.saveAndFlush(
                ConversationThread.openedBy(reference, merchantId, accountId, sentAt));
        Message message = messages.saveAndFlush(new Message(thread.getId(), SenderType.BUYER, body, sentAt));
        log.debug("Thread {} opened with message {}", thread.getId(), message.getId());
        return new Sent(thread, message);
    }

    /** Truncated to what the database stores, so the answer matches a later read. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
