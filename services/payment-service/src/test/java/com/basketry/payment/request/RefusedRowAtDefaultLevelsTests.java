package com.basketry.payment.request;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a charge's row at the service's own
 * levels. The card number, the refused amount and the database's error text
 * are in no line. Each test's canary is a line of its own: the charge that
 * succeeds after the refusal, Spring Kafka's retry line, or the repeated
 * charge's line. Its own context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "basketry.test.context=refused-row-default-levels")
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    /** Mutation: application.yml's org.hibernate.orm.jdbc.error line removed (Hibernate logs the row at WARN). */
    @Test
    void aRowRefusedByACheckIsInNoLine(CapturedOutput output) {
        int from = output.getAll().length();
        refusedByACheckDirectly(9101);

        assertThat(since(output, from)).contains(chargeLine(9101));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /**
     * Mutations: the org.hibernate.orm.jdbc.error line removed (the row at
     * WARN, at every retry); PaymentRequestConsumerConfig's dead-letter line
     * given the exception (the database's error text).
     */
    @Test
    void aRowRefusedByACheckIsInNoLineThroughTheListener(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        refusedByACheckThroughTheListener(9102);

        assertThat(since(output, from)).contains(RETRY_LINE).contains(DEAD_LETTER_LINE)
                .contains(chargeLine(9102));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /** Mutation: the org.hibernate.orm.jdbc.error line removed (the duplicate key at WARN). */
    @Test
    void aLostRaceIsInNoLine(CapturedOutput output) {
        int from = output.getAll().length();
        lostRaceDirectly(9103);

        assertThat(since(output, from)).contains(repeatLine(9103));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /** Mutation: the org.hibernate.orm.jdbc.error line removed. */
    @Test
    void aLostRaceIsInNoLineThroughTheListener(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        lostRaceThroughTheListener(9104);

        assertThat(since(output, from)).contains(repeatLine(9104));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /**
     * At these levels nothing prints a refusal at the commit (no mutation of
     * application.yml turns it red; RefusedRowAtRootTraceTests covers the
     * org.springframework.orm.jpa line). Kept for the canary and the retry.
     */
    @Test
    void aRowRefusedByTheCommitIsInNoLine(CapturedOutput output) {
        int from = output.getAll().length();
        refusedByTheCommitDirectly(9105);

        assertThat(since(output, from)).contains(chargeLine(9105));
        assertNoLineHoldsTheRow(since(output, from));
    }

    /** Mutation: the dead-letter line given the exception. */
    @Test
    void aRowRefusedByTheCommitIsInNoLineThroughTheListener(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        refusedByTheCommitThroughTheListener(9106);

        assertThat(since(output, from)).contains(RETRY_LINE).contains(DEAD_LETTER_LINE)
                .contains(chargeLine(9106));
        assertNoLineHoldsTheRow(since(output, from));
    }
}
