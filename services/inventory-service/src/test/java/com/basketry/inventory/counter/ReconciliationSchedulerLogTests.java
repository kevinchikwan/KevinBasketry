package com.basketry.inventory.counter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;

/** A reconciliation that fails is logged by the exception's class only (as the outbox relay's pass). */
@ExtendWith(OutputCaptureExtension.class)
class ReconciliationSchedulerLogTests {

    /** Mutation: ReconciliationScheduler logs the exception's text (its message holds the sentinel). */
    @Test
    void aFailedReconciliationIsLoggedByClassOnly(CapturedOutput output) {
        StockReconciler reconciler = mock(StockReconciler.class);
        when(reconciler.reconcileAll())
                .thenThrow(new DataIntegrityViolationException("Failing row contains (42, 3, 10, rowsentinel7q)"));

        new ReconciliationScheduler(reconciler).reconcilePeriodically();

        assertThat(output.getAll())
                .contains("Stock counter reconciliation failed: org.springframework.dao.DataIntegrityViolationException")
                .doesNotContain("rowsentinel7q");
    }
}