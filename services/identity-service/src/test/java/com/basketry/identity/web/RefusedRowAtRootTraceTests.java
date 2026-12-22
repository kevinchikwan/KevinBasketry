package com.basketry.identity.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.identity.support.LogLevelsRestored;
import com.basketry.identity.support.LogLine;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses an account row with the ROOT logger
 * at TRACE, so every logger nobody has listed logs at its most detailed. The
 * email, the password and its hash are in no line and no answer, but the
 * test's own DDL. This is the alarm for loggers neither DESIGN nor
 * application.yml names (a new library, an upgrade that moves a category).
 * Only application.yml's own pins hold here: a setting for the exact name is
 * the only thing that overrides them. ROOT is put back afterwards
 * (LogLevelsRestored). Its own context (basketry.test.context).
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
     * values); org.hibernate.orm.core (the flushed entity);
     * org.hibernate.orm.resource (a statement's toString with its values);
     * org.postgresql (the driver's bound values and the failing row);
     * org.springframework.transaction (the rollback line);
     * org.springframework.web.method.HandlerMethod (the exception as the
     * catch-all's argument); ExceptionHandlerExceptionResolver ("Resolved
     * [...]" with the exception's message).
     */
    @Test
    void noLoggerAtTraceQuotesTheRefusedRow(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        refusedByACheck().forEach(DatabaseRefusalTestBase::assertNothingSecretIn);

        assertTheCaptureIsAtTrace(since(output, from), true);
        assertNoLineHoldsASecret(since(output, from));
    }

    /** Mutations: the org.hibernate.orm.jdbc.error line removed; the org.postgresql line removed. */
    @Test
    void noLoggerAtTraceQuotesTheEmailOfALostRace(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingSecretIn(lostRaceOnTheEmail());

        assertTheCaptureIsAtTrace(since(output, from), false);
        assertNoLineHoldsASecret(since(output, from));
    }

    /**
     * Mutation: application.yml's org.springframework.orm.jpa line removed
     * (JpaTransactionManager prints an exception the commit raised, at DEBUG).
     * The tests above cannot detect it: there the explicit flush is refused.
     */
    @Test
    void noLoggerAtTraceQuotesTheEmailRefusedByTheCommit(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingSecretIn(refusedByTheCommit());

        assertTheCaptureIsAtTrace(since(output, from), true);
        assertNoLineHoldsASecret(since(output, from));
    }

    /**
     * Without this the check after it would pass on an empty capture. Only
     * this test's own lines count, so no logger that writes only at startup
     * (Hikari) is a canary here.
     */
    private static void assertTheCaptureIsAtTrace(String output, boolean handled) {
        if (handled) {
            assertThat(output).contains(UNEXPECTED);
        }
        List<LogLine> lines = LogLine.in(output);
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogLine.assertEachLogged(lines, "org.springframework.web", "org.springframework.security", "org.hibernate");
        if (handled) {
            // These two tests run the test's own DDL through JdbcTemplate; the race runs none.
            LogLine.assertEachLogged(lines, "org.springframework.jdbc");
        }
    }
}