package com.basketry.order.web;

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
 * Only in postgresTest: PostgreSQL refuses a checkout's row with the ROOT
 * logger at TRACE, so every logger nobody has listed logs at its most detailed
 * (DatabaseRefusalTestBase). The alarm for loggers neither DESIGN nor
 * application.yml names (a new library, an upgrade that moves a category).
 * Only application.yml's own holds work here: a setting for the exact name is
 * the only thing that overrides them, and this test sets none. ROOT is put
 * back afterwards (LogLevelsRestored). Its own context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "basketry.test.context=refused-row-root-trace"})
class RefusedRowAtRootTraceTests extends DatabaseRefusalTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored();

    /**
     * Detects each of application.yml's lines removed: those that print bound
     * values, org.hibernate.orm.core, org.hibernate.orm.jdbc,
     * org.hibernate.orm.resource and org.postgresql, and those that print the
     * database's error text, org.hibernate.orm.jdbc.error,
     * org.springframework.transaction, HandlerMethod (the exception as the
     * catch-all's argument) and ExceptionHandlerExceptionResolver
     * ("Resolved [...]" with its message). It cannot detect DataSourceUtils
     * removed, which logs nothing on this path (only ApplicationFileTests
     * does), nor org.springframework.orm.jpa, which prints the exception only
     * when the commit raises it (RefusedTimerUpdateAtRootTraceTests does).
     */
    @Test
    void noLoggerAtTraceQuotesTheRefusedCouponCode(CapturedOutput output) throws Exception {
        assertThat(refusedForTheCouponCode()).doesNotContainIgnoringCase(COUPON_SENTINEL);

        assertTheCaptureIsAtTrace(output.getAll());
        assertNoLineHolds(output.getAll(), COUPON_SENTINEL);
    }

    /**
     * Detects the four lines whose loggers print the whole payload removed:
     * org.hibernate.orm.core, org.hibernate.orm.jdbc,
     * org.hibernate.orm.resource and org.postgresql. It cannot detect the
     * lines that hold the database's error text (org.hibernate.orm.jdbc.error,
     * org.springframework.transaction, HandlerMethod,
     * ExceptionHandlerExceptionResolver): PostgreSQL cuts the payload before
     * the card number.
     */
    @Test
    void noLoggerAtTraceQuotesTheRefusedCardNumber(CapturedOutput output) throws Exception {
        assertThat(refusedForTheCardNumber()).doesNotContain(CARD_SENTINEL);

        assertTheCaptureIsAtTrace(output.getAll());
        assertNoLineHolds(output.getAll(), CARD_SENTINEL);
    }

    /** Without this the check after it would pass on an empty capture. */
    private static void assertTheCaptureIsAtTrace(String output) {
        assertThat(output).contains(UNEXPECTED);
        List<LogLine> lines = LogLine.in(output);
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogLine.assertEachLogged(lines, "org.springframework.web", "org.springframework.security",
                "org.hibernate", "com.zaxxer.hikari", "com.basketry");
    }
}
