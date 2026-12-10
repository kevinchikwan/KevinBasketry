package com.basketry.conversation.thread;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.ConversationServiceTestBase;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The entities against V1, through JPA, on H2 and on PostgreSQL: the ids come
 * from the sequences one at a time, the times keep microseconds, and the
 * thread's row lock makes a second writer wait.
 */
class ThreadPersistenceTests extends ConversationServiceTestBase {

    static final String REFERENCE = "ORD-ABCDEFGHIJKLMNOPQRST";

    @Autowired
    private ThreadRepository threads;

    @Autowired
    private MessageRepository messages;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private ConversationThread opened(String reference, long merchantId) {
        Instant at = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return threads.saveAndFlush(ConversationThread.openedBy(reference, merchantId, 12, at));
    }

    /**
     * V1's sequences are INCREMENT BY 1, and so are the generators
     * (allocationSize = 1): two messages, and two threads, get ascending ids 1
     * apart. Mutation: {@code allocationSize = 50} on message_id (Hibernate
     * refuses the mapping, or the ids are 50 apart).
     */
    @Test
    void idsAreTakenOneAtATime() {
        ConversationThread first = opened(REFERENCE, 3);
        ConversationThread second = opened(REFERENCE, 5);
        Message one = messages.saveAndFlush(new Message(first.getId(), SenderType.BUYER, "one", clock.instant()));
        Message two = messages.saveAndFlush(new Message(first.getId(), SenderType.MERCHANT, "two", clock.instant()));

        assertThat(second.getId()).isEqualTo(first.getId() + 1);
        assertThat(two.getId()).isEqualTo(one.getId() + 1);
    }

    /** What is saved is what is read back; times keep their microseconds. */
    @Test
    void aThreadAndItsMessagesAreReadBackAsSaved() {
        ConversationThread thread = opened(REFERENCE, 3);
        Instant sentAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        messages.saveAndFlush(new Message(thread.getId(), SenderType.BUYER, "hello", sentAt));

        ConversationThread read = threads.findById(thread.getId()).orElseThrow();
        assertThat(read.getOrderReference()).isEqualTo(REFERENCE);
        assertThat(read.getStatus()).isEqualTo(ThreadStatus.OPEN);
        assertThat(read.getMessageCount()).isEqualTo(1);
        assertThat(read.getCreatedAt()).isEqualTo(sentAt);
        assertThat(sentAt.getNano() % 1000).isZero();
        assertThat(sentAt.getNano()).isEqualTo(123_456_000);
        assertThat(messages.findByThreadIdOrderByIdAsc(thread.getId()))
                .singleElement()
                .satisfies(message -> assertThat(message.getBody()).isEqualTo("hello"));
        assertThat(read.toString()).doesNotContain("hello");
        assertThat(messages.findByThreadIdOrderByIdAsc(thread.getId()).getFirst().toString()).doesNotContain("hello");
    }

    /**
     * findForUpdate locks the thread's row: a second transaction asking for it
     * waits until the first commits, then sees its change. Every wait is at
     * most 30 s and fails saying why. Mutation: {@code @Lock} removed (the
     * second reads at once, the old count).
     */
    @Test
    void findForUpdateMakesASecondWriterWait() throws Exception {
        opened(REFERENCE, 3);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> transaction.executeWithoutResult(status -> {
            ConversationThread thread = threads.findForUpdate(REFERENCE, 3).orElseThrow();
            thread.messageAdded(SenderType.MERCHANT, clock.instant());
            threads.flush();
            locked.countDown();
            await(release, "the test never released the first transaction");
        }));
        assertThat(locked.await(30, TimeUnit.SECONDS)).as("the first transaction did not lock within 30 s").isTrue();
        CompletableFuture<Integer> second = CompletableFuture.supplyAsync(() -> transaction.execute(status ->
                threads.findForUpdate(REFERENCE, 3).orElseThrow().getMessageCount()));

        Thread.sleep(500);
        assertThat(second).as("the second transaction read the thread while the first held its lock").isNotDone();
        release.countDown();
        first.get(30, TimeUnit.SECONDS);
        assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(2);
    }

    private static void await(CountDownLatch latch, String why) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError(why + " within 30 s");
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new AssertionError(why + ": interrupted");
        }
    }
}
