package com.basketry.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a product row, at the levels the
 * service runs with (no logger turned up): the production case. Nothing of the
 * row or of the database's text is in a line or an answer. Its own context
 * (basketry.test.context). The canary of each test is the handler's line.
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "basketry.test.context=refused-row-default-levels")
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    /**
     * Mutations: application.yml's org.hibernate.orm.jdbc.error line removed
     * (Hibernate logs the failing row at WARN); the catch-all handler removed
     * (the exception leaves MockMvc unanswered); the handler logs the exception
     * besides its class.
     */
    @Test
    void aRefusedCreateIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(createRefusedByACheck());

        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNothingOfTheRowIn(since(output, from));
    }

    /** The same mutations. */
    @Test
    void aRefusedUpdateIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(updateRefusedByACheck());

        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNothingOfTheRowIn(since(output, from));
    }

    /**
     * Mutations: the catch-all handler removed; the handler logs the exception
     * besides its class. It cannot detect application.yml's
     * org.springframework.orm.jpa line removed, which needs DEBUG
     * (RefusedRowAtRootTraceTests).
     */
    @Test
    void aCreateRefusedByTheCommitIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(createRefusedByTheCommit());

        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNothingOfTheRowIn(since(output, from));
    }
}