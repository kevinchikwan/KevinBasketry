package com.basketry.promotion.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.promotion.support.LogLevelsRestored;
import com.basketry.promotion.support.LogLine;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a coupon row with the ROOT logger at
 * TRACE, so every logger nobody has listed logs at its most detailed. The code
 * is in no line and no answer, but the test's own DDL. This is the alarm for
 * loggers neither DESIGN nor application.yml names (a new library, an upgrade
 * that moves a category). Only application.yml's own pins hold here: a setting
 * for the exact name is the only thing that overrides them. ROOT is put back
 * afterwards (LogLevelsRestored). Its own context (basketry.test.context).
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
     * Mutations, each removing one of application.yml's lines:
     * org.hibernate.orm.jdbc.error; org.hibernate.orm.jdbc (bind's bound
     * values); org.hibernate.orm.core (the flushed entity); org.hibernate.orm.resource
     * (a statement's toString with its values); org.postgresql (the driver's
     * bound values and the failing row); org.springframework.transaction (the
     * rollback line); org.springframework.web.method.HandlerMethod (the
     * exception as the catch-all's argument); ExceptionHandlerExceptionResolver
     * ("Resolved [...]" with the exception's message).
     */
    @Test
    void noLoggerAtTraceQuotesTheRefusedRow(CapturedOutput output) throws Exception {
        for (String answer : bothRefusedByTheDatabase()) {
            assertThat(answer.toUpperCase(Locale.ROOT)).doesNotContain(SENTINEL);
        }

        assertTheCaptureIsAtTrace(output.getAll());
        assertNoLineHolds(output.getAll(), SENTINEL);
    }

    /**
     * Mutation: application.yml's org.springframework.orm.jpa line removed
     * (JpaTransactionManager prints an exception the commit raised, at DEBUG).
     * The test above cannot detect it: there the explicit flush is refused.
     */
    @Test
    void noLoggerAtTraceQuotesTheCodeRefusedByTheCommit(CapturedOutput output) throws Exception {
        assertThat(refusedByTheCommit().toUpperCase(Locale.ROOT)).doesNotContain(SENTINEL);

        assertTheCaptureIsAtTrace(output.getAll());
        assertNoLineHolds(output.getAll(), SENTINEL);
    }

    /** Without this the check after it would pass on an empty capture. */
    private static void assertTheCaptureIsAtTrace(String output) {
        assertThat(output).contains(UNEXPECTED);
        List<LogLine> lines = LogLine.in(output);
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogLine.assertEachLogged(lines, "org.springframework.web", "org.springframework.security", "org.hibernate",
                "com.zaxxer.hikari", "com.basketry");
    }
}
