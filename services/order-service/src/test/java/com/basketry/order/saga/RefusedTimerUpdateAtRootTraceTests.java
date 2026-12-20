package com.basketry.order.saga;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.order.support.LogLevelsRestored;
import com.basketry.order.support.LogLine;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: the refused timer update with the ROOT logger at TRACE
 * (TimerRefusalTestBase), which is put back afterwards (LogLevelsRestored).
 * Its own context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "basketry.test.context=refused-timer-root-trace"})
class RefusedTimerUpdateAtRootTraceTests extends TimerRefusalTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored();

    /**
     * Mutations: SagaTimer logs the exception's text again; application.yml's
     * org.springframework.orm.jpa line removed (JpaTransactionManager prints
     * the exception at DEBUG: the update is flushed by the commit, so the
     * commit raises it). It cannot detect the two Spring MVC lines removed, as
     * there is no web layer on this path, nor the two schedulers' lines.
     */
    @Test
    void noLoggerAtTraceQuotesTheCouponCode(CapturedOutput output) {
        long id = refusedTimerUpdate();

        assertLoggedByClassOnly(output.getAll(), id);
        // Without these the check after them would pass on an empty capture.
        List<LogLine> lines = LogLine.in(output.getAll());
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogLine.assertEachLogged(lines, "org.springframework.jdbc", "org.hibernate", "com.zaxxer.hikari",
                "com.basketry");
        assertNoLineHoldsTheCode(output.getAll());
    }
}
