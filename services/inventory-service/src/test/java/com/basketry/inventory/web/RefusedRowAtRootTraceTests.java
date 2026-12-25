package com.basketry.inventory.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.inventory.support.LogLevelsRestored;
import com.basketry.inventory.support.LogLine;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a stock or reservation row with the
 * ROOT logger at TRACE, so every logger nobody has listed logs at its most
 * detailed. Nothing of the row or of the database's text is in a line or an
 * answer. This is the alarm for loggers neither DESIGN nor application.yml
 * names (a new library, an upgrade that moves a category). Only
 * application.yml's own pins hold here: a setting for the exact name is the
 * only thing that overrides them. The listeners are off, because the Kafka
 * client prints whole records at TRACE and no secret is in them. ROOT is put
 * back afterwards (LogLevelsRestored; mutation: its restoring line removed).
 * Its own context (basketry.test.context).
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
     * org.hibernate.orm.jdbc.error; org.hibernate.orm.jdbc (extract's read
     * stock); org.postgresql (the driver's read values and the failing row);
     * org.springframework.transaction (the rollback line);
     * org.springframework.web.method.HandlerMethod (the exception as the
     * catch-all's argument); ExceptionHandlerExceptionResolver ("Resolved
     * [...]" with the exception's message).
     */
    @Test
    void noLoggerAtTraceQuotesARefusedAdjustment(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(adjustmentRefusedByACheck());

        assertTheWebCaptureIsAtTrace(since(output, from));
        assertNothingOfTheRowIn(since(output, from));
    }

    /**
     * Mutation: application.yml's org.springframework.orm.jpa line removed
     * (JpaTransactionManager prints an exception the commit raised, at DEBUG).
     */
    @Test
    void noLoggerAtTraceQuotesAnAdjustmentRefusedByTheCommit(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(adjustmentRefusedByTheCommit());

        assertTheWebCaptureIsAtTrace(since(output, from));
        assertNothingOfTheRowIn(since(output, from));
    }

    /**
     * Mutations, each removing one of application.yml's lines:
     * org.hibernate.orm.jdbc.error; org.hibernate.orm.jdbc (bind's bound
     * values); org.hibernate.orm.core (the flushed entity);
     * org.hibernate.orm.resource (a statement's toString with its values);
     * org.postgresql; org.springframework.transaction. The reservation's key
     * is printed (org.hibernate.orm.event) and is no leak: ids only.
     */
    @Test
    void noLoggerAtTraceQuotesARefusedReserve(CapturedOutput output) {
        int from = output.getAll().length();
        reserveRefusedByACheck();

        assertThat(since(output, from)).contains("Reserved 2 of product 42 for order 8");
        assertTheCaptureIsAtTrace(since(output, from));
        assertNothingOfTheRowIn(since(output, from));
    }

    private static void assertTheWebCaptureIsAtTrace(String output) {
        assertThat(output).contains(UNEXPECTED);
        assertTheCaptureIsAtTrace(output);
        LogLine.assertEachLogged(LogLine.in(output), "org.springframework.web", "org.springframework.security");
    }

    /**
     * Without this the check after it would pass on an empty capture. Only this
     * test's own lines count, so no logger that writes only at startup (Hikari)
     * is a canary here. The SQL line shows the refused statement's logger ran.
     */
    private static void assertTheCaptureIsAtTrace(String output) {
        List<LogLine> lines = LogLine.in(output);
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogLine.assertEachLogged(lines, "org.hibernate.SQL", "org.springframework.jdbc");
    }
}