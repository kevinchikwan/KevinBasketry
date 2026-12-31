package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.LogCanaries;
import com.basketry.conversation.support.LogLevelsRestored;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a row holding a message body, with
 * the ROOT logger at TRACE, so every logger nobody has listed logs at its
 * most detailed. The body is in no line but the test's own DDL. This is the
 * alarm for loggers neither DESIGN nor application.yml names (a new library,
 * an upgrade that moves a category). Only application.yml's own pins hold
 * here: a setting for the exact name is the only thing that overrides them.
 * ROOT is put back afterwards (LogLevelsRestored). Its own context
 * (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=refused-row-root-trace"})
class RefusedRowAtRootTraceTests extends DatabaseRefusalTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored();

    /**
     * The PostgreSQL driver logs nothing at INFO, so it has no canary here; with
     * its line removed it logs thousands of lines and this test fails on them.
     * Mutations, each removing one of application.yml's lines: org.hibernate.orm.jdbc.error;
     * org.springframework.transaction; org.postgresql (the driver's bound values
     * and the failing row); org.hibernate.orm.resource (a statement's toString
     * with its values); org.hibernate.orm.jdbc (bind's bound values).
     */
    @Test
    void noLoggerAtTraceQuotesTheRefusedRow(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        bothRefusedByTheDatabase();

        assertTheCaptureIsAtTrace(since(output, from));
        assertNoLineHolds(since(output, from), SENTINEL);
    }

    /**
     * Mutation: application.yml's org.springframework.orm.jpa line removed
     * (JpaTransactionManager prints an exception the commit raised, at DEBUG).
     * The test above cannot detect it: there the explicit flush is refused.
     */
    @Test
    void noLoggerAtTraceQuotesTheRowRefusedByTheCommit(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        bothRefusedByTheCommit();

        assertTheCaptureIsAtTrace(since(output, from));
        assertNoLineHolds(since(output, from), SENTINEL);
    }

    /**
     * Without this the check after it would pass on an empty capture. Only the
     * test's own lines count, so no logger that writes only at startup (Hikari)
     * is a canary here.
     */
    private static void assertTheCaptureIsAtTrace(String logged) {
        assertThat(logged).contains(UNEXPECTED_LINE);
        assertThat(logged.lines().filter(line -> line.startsWith("LOG TRACE ")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogCanaries.assertEachLogged(logged, "org.springframework.web", "org.springframework.security",
                "org.springframework.jdbc", "org.hibernate", "com.basketry");
    }
}
