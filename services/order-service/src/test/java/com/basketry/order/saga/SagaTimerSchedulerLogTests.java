package com.basketry.order.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;

/** A timer pass that fails outside one order's step is logged by the exception's class only. */
@ExtendWith(OutputCaptureExtension.class)
class SagaTimerSchedulerLogTests {

    /** Mutation: SagaTimerScheduler logs the exception's text (its message holds the sentinel). */
    @Test
    void aFailedPassIsLoggedByClassOnly(CapturedOutput output) {
        SagaTimer timer = mock(SagaTimer.class);
        when(timer.pass()).thenThrow(new DataIntegrityViolationException("Failing row contains (REFUSEDCODE-7Q2Z)"));

        new SagaTimerScheduler(timer).tick();

        assertThat(output.getAll())
                .contains("Saga timer pass failed: org.springframework.dao.DataIntegrityViolationException")
                .doesNotContain("REFUSEDCODE");
    }
}
