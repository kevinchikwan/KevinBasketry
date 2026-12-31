package com.basketry.order.results;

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

/** Which failures are a refused row, and the waits it gets (DESIGN.md Section 5, order-service results). */
class ResultConsumerConfigTests {

    /**
     * A refusal anywhere in the cause chain counts, also under another
     * database exception. Mutation: only the outermost exception looked at.
     */
    @Test
    void aRefusedRowIsFoundAnywhereInTheChain() {
        DataIntegrityViolationException refused = new DataIntegrityViolationException("refused");

        assertThat(List.of(refused, new DuplicateKeyException("refused"), new IllegalStateException(refused),
                new TransactionSystemException("commit", refused)))
                .allSatisfy(failure -> assertThat(ResultConsumerConfig.isRefusedRow(failure)).isTrue());
    }

    /**
     * An outage, the order's row lock and a bad schema (a missing column) say
     * nothing about the row: database failures, but not refusals, so retried
     * with no limit. Mutation: isRefusedRow true for any DataAccessException.
     */
    @Test
    void otherDatabaseFailuresAreNotRefusals() {
        assertThat(List.of(new DataAccessResourceFailureException("down"), new CannotAcquireLockException("lock"),
                new InvalidDataAccessResourceUsageException("no such column"),
                new CannotCreateTransactionException("down")))
                .allSatisfy(failure -> {
                    assertThat(ResultConsumerConfig.isRefusedRow(failure)).isFalse();
                    assertThat(ResultConsumerConfig.isDatabaseFailure(failure)).isTrue();
                });
    }

    /** 5 attempts: the first, and one after each of 4 waits. Mutation: REFUSED_ROW_ATTEMPTS at 6. */
    @Test
    void aRefusedRowWaitsOneTwoFourAndEightSeconds() {
        ResultProperties properties = new ResultProperties(3, (short) 1, Duration.ofSeconds(1),
                Duration.ofSeconds(60));
        BackOffExecution execution = ResultConsumerConfig.limited(properties).start();

        List<Long> waits = new ArrayList<>();
        for (long wait = execution.nextBackOff(); wait != BackOffExecution.STOP; wait = execution.nextBackOff()) {
            waits.add(wait);
        }

        assertThat(waits).containsExactly(1000L, 2000L, 4000L, 8000L);
    }
}
