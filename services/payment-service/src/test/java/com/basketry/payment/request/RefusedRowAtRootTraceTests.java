package com.basketry.payment.request;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.payment.support.LogLevelsRestored;
import com.basketry.payment.support.LogLine;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a charge's row with the ROOT logger
 * at TRACE, so every logger nobody has listed logs at its most detailed. The
 * card number, the refused amount and the database's error text are in no
 * line. This is the alarm for loggers neither DESIGN nor application.yml names
 * (a new library, an upgrade that moves a category). Two loggers stay at
 * DEBUG, as in KafkaCardNumberLeakTests and as they must in production: the
 * Kafka client and Spring's DefaultKafkaProducerFactory print whole records
 * at TRACE (DESIGN.md Section 5). Every level is put back afterwards
 * (LogLevelsRestored). Its own context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "logging.level.org.apache.kafka=DEBUG",
        "logging.level.org.springframework.kafka.core.DefaultKafkaProducerFactory=DEBUG",
        "basketry.test.context=refused-row-root-trace"})
class RefusedRowAtRootTraceTests extends DatabaseRefusalTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.apache.kafka",
            "org.springframework.kafka.core.DefaultKafkaProducerFactory");

    /**
     * Mutations, each removing one of application.yml's lines:
     * org.hibernate.orm.jdbc.error; org.hibernate.orm.jdbc (bind's bound
     * values); org.hibernate.orm.core (the flushed entity);
     * org.hibernate.orm.resource (a statement's toString with its values);
     * org.postgresql (the driver's bound values and the failing row);
     * org.springframework.transaction (the rollback line).
     */
    @Test
    void noLoggerAtTraceQuotesARowRefusedByACheck(CapturedOutput output) {
        int from = output.getAll().length();
        refusedByACheckDirectly(9201);

        assertTheCaptureIsAtTrace(since(output, from), true, false);
        assertThat(since(output, from)).contains(chargeLine(9201));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /**
     * The same mutations, through the listener's retries; and application.yml's
     * org.springframework.messaging.handler.HandlerMethod line removed (every
     * listener call's arguments, the whole record with the card number, at
     * TRACE), as in the other two listener tests.
     */
    @Test
    void noLoggerAtTraceQuotesARowRefusedByACheckThroughTheListener(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        refusedByACheckThroughTheListener(9202);

        assertTheCaptureIsAtTrace(since(output, from), true, true);
        assertThat(since(output, from)).contains(RETRY_LINE).contains(DEAD_LETTER_LINE)
                .contains(chargeLine(9202));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /** Mutations: the org.hibernate.orm.jdbc.error line removed; the org.postgresql line removed. */
    @Test
    void noLoggerAtTraceQuotesALostRace(CapturedOutput output) {
        int from = output.getAll().length();
        lostRaceDirectly(9203);

        assertTheCaptureIsAtTrace(since(output, from), false, false);
        assertThat(since(output, from)).contains(repeatLine(9203));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /** The same mutations; and the org.springframework.messaging.handler.HandlerMethod line removed. */
    @Test
    void noLoggerAtTraceQuotesALostRaceThroughTheListener(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        lostRaceThroughTheListener(9204);

        assertTheCaptureIsAtTrace(since(output, from), false, true);
        assertThat(since(output, from)).contains(repeatLine(9204));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /**
     * Mutation: application.yml's org.springframework.orm.jpa line removed
     * (JpaTransactionManager prints an exception the commit raised, at DEBUG).
     * The CHECK tests cannot detect it: there the flush is refused.
     */
    @Test
    void noLoggerAtTraceQuotesARowRefusedByTheCommit(CapturedOutput output) {
        int from = output.getAll().length();
        refusedByTheCommitDirectly(9205);

        assertTheCaptureIsAtTrace(since(output, from), true, false);
        assertThat(since(output, from)).contains(chargeLine(9205));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /**
     * The same mutation, through the listener's retries; and the
     * org.springframework.messaging.handler.HandlerMethod line removed.
     */
    @Test
    void noLoggerAtTraceQuotesARowRefusedByTheCommitThroughTheListener(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        refusedByTheCommitThroughTheListener(9206);

        assertTheCaptureIsAtTrace(since(output, from), true, true);
        assertThat(since(output, from)).contains(RETRY_LINE).contains(DEAD_LETTER_LINE)
                .contains(chargeLine(9206));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /**
     * Without this the check after it would pass on an empty capture. Only
     * this test's own lines count, so no logger that writes only at startup
     * (Hikari) is a canary here. Through the listener, Spring Kafka's own
     * lines; called directly no listener runs, so Hibernate's statement line
     * of the charge's insert instead.
     */
    private static void assertTheCaptureIsAtTrace(String output, boolean ranDdl, boolean throughTheListener) {
        List<LogLine> lines = LogLine.in(output);
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogLine.assertEachLogged(lines, "org.hibernate", "com.basketry");
        if (throughTheListener) {
            LogLine.assertEachLogged(lines, "org.springframework.kafka");
        } else {
            LogLine.assertEachLogged(lines, "org.hibernate.SQL");
            assertThat(output).contains("insert into payment_transaction");
        }
        if (ranDdl) {
            // These tests run their own DDL through JdbcTemplate; the races run none.
            LogLine.assertEachLogged(lines, "org.springframework.jdbc");
        }
    }
}
