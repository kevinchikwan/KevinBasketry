package com.basketry.payment.request;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.util.backoff.BackOffExecution;

/** Which failures are a refused row, and the waits it gets (DESIGN.md Section 5, payment-service requests). */
class PaymentRequestConsumerConfigTests {

    /**
     * A refusal anywhere in the cause chain counts, also under another
     * database exception. Mutation: only the outermost exception looked at.
     */
    @Test
    void aRefusedRowIsFoundAnywhereInTheChain() {
        DataIntegrityViolationException refused = new DataIntegrityViolationException("refused");

        assertThat(List.of(refused, new DuplicateKeyException("refused"), new IllegalStateException(refused),
                new TransactionSystemException("commit", refused)))
                .allSatisfy(failure -> assertThat(PaymentRequestConsumerConfig.isRefusedRow(failure)).isTrue());
    }

    /**
     * An outage, a lock and a bad schema (a missing column) say nothing about
     * the row: database failures, but not refusals, so retried with no limit.
     * Mutation: isRefusedRow true for any DataAccessException.
     */
    @Test
    void otherDatabaseFailuresAreNotRefusals() {
        assertThat(List.of(new DataAccessResourceFailureException("down"), new CannotAcquireLockException("lock"),
                new InvalidDataAccessResourceUsageException("no such column"),
                new CannotCreateTransactionException("down")))
                .allSatisfy(failure -> {
                    assertThat(PaymentRequestConsumerConfig.isRefusedRow(failure)).isFalse();
                    assertThat(PaymentRequestConsumerConfig.isDatabaseFailure(failure)).isTrue();
                });
    }

    /** 5 attempts: the first, and one after each of 4 waits. Mutation: REFUSED_ROW_ATTEMPTS at 6. */
    @Test
    void aRefusedRowWaitsOneTwoFourAndEightSeconds() {
        PaymentRequestProperties properties = new PaymentRequestProperties("charges", "refunds", 3, (short) 1,
                Duration.ofSeconds(1), Duration.ofSeconds(60), new PaymentRequestProperties.Consumer(true));
        BackOffExecution execution = PaymentRequestConsumerConfig.limited(properties).start();

        List<Long> waits = new ArrayList<>();
        for (long wait = execution.nextBackOff(); wait != BackOffExecution.STOP; wait = execution.nextBackOff()) {
            waits.add(wait);
        }

        assertThat(waits).containsExactly(1000L, 2000L, 4000L, 8000L);
    }
}
