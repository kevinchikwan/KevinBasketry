package com.basketry.identity.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses an account row, at the levels the
 * service runs with (no logger turned up): the production case. The email,
 * the password and its hash are in no line and no answer, but the test's own
 * DDL. Its own context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "basketry.test.context=refused-row-default-levels")
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    /**
     * Mutations: application.yml's org.hibernate.orm.jdbc.error line removed
     * (Hibernate logs the failing row, email and hash, at WARN); the catch-all
     * handler removed (the link's exception leaves MockMvc unanswered); the
     * handler logs the exception instead of its class.
     */
    @Test
    void theRefusedRowIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        refusedByACheck().forEach(DatabaseRefusalTestBase::assertNothingSecretIn);

        // The canary: the handler's line, so the capture is not empty.
        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNoLineHoldsASecret(since(output, from));
    }

    /**
     * A 409, so the handler logs nothing, and at these levels nothing else
     * does: no canary line. The mutation shows the capture works.
     * Mutation: application.yml's org.hibernate.orm.jdbc.error line removed
     * (Hibernate logs the duplicate email at WARN).
     */
    @Test
    void theEmailOfALostRaceIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingSecretIn(lostRaceOnTheEmail());

        assertNoLineHoldsASecret(since(output, from));
    }

    /**
     * Mutations: the catch-all handler removed; the handler logs the
     * exception instead of its class. It cannot detect application.yml's
     * org.springframework.orm.jpa line removed, which needs DEBUG
     * (RefusedRowAtRootTraceTests).
     */
    @Test
    void theEmailRefusedByTheCommitIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingSecretIn(refusedByTheCommit());

        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNoLineHoldsASecret(since(output, from));
    }
}