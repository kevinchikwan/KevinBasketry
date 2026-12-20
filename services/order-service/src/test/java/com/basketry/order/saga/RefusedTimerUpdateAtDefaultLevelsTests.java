package com.basketry.order.saga;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: the refused timer update with no logger turned up: the
 * production case (TimerRefusalTestBase). Its own context
 * (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "basketry.test.context=refused-timer-default-levels")
class RefusedTimerUpdateAtDefaultLevelsTests extends TimerRefusalTestBase {

    /**
     * Mutation: SagaTimer logs the exception's text again (its line quotes the
     * row). It also detects application.yml's org.hibernate.orm.jdbc.error line
     * removed. It cannot detect the two schedulers' lines, which the timer's
     * own catch keeps this refusal from: SagaTimerSchedulerLogTests and
     * OutboxRelaySchedulerLogTests do.
     */
    @Test
    void theCouponCodeIsInNoLineAtTheServicesLevels(CapturedOutput output) {
        long id = refusedTimerUpdate();

        assertLoggedByClassOnly(output.getAll(), id);
        assertNoLineHoldsTheCode(output.getAll());
    }
}
