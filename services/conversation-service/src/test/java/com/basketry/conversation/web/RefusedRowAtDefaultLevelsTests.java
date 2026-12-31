package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.LogCanaries;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a row holding a message body, at the
 * levels the service runs with (no logger turned up): the production case.
 * The body is in no line but the test's own DDL. Its own context
 * (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=refused-row-default-levels"})
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    /** Mutation: application.yml's org.hibernate.orm.jdbc.error line removed (Hibernate logs the row at WARN). */
    @Test
    void theRefusedRowIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        bothRefusedByTheDatabase();

        // The canary: the controller's ERROR line, so the capture is not empty.
        assertThat(since(output, from)).contains("LOG ERROR " + UNEXPECTED_LINE);
        assertNoLineHolds(since(output, from), SENTINEL);
    }

    /**
     * Mutation: the controller logs the exception's message. It cannot detect
     * application.yml's org.springframework.orm.jpa line removed, which needs
     * DEBUG (RefusedRowAtRootTraceTests).
     */
    @Test
    void theRowRefusedByTheCommitIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        bothRefusedByTheCommit();

        assertThat(since(output, from)).contains("LOG ERROR " + UNEXPECTED_LINE);
        assertNoLineHolds(since(output, from), SENTINEL);
    }
}
