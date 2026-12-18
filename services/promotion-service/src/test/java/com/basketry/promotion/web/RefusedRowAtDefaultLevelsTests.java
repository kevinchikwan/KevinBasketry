package com.basketry.promotion.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.promotion.support.LogCanaries;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a coupon row, at the levels the
 * service runs with (no logger turned up): the production case. The code is in
 * no line and no answer, but the test's own DDL. Its own context
 * (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=refused-row-default-levels"})
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    /**
     * Mutations: application.yml's org.hibernate.orm.jdbc.error line removed
     * (Hibernate logs the row at WARN); the catch-all handler removed (the
     * exception leaves MockMvc unanswered); the handler logs the exception
     * instead of its class.
     */
    @Test
    void theRefusedRowIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        for (String answer : bothRefusedByTheDatabase()) {
            assertThat(answer.toUpperCase(Locale.ROOT)).doesNotContain(SENTINEL);
        }

        // The canary: the handler's ERROR line, so the capture is not empty.
        assertThat(output.getAll()).contains("LOG ERROR " + UNEXPECTED_LINE);
        assertNoLineHolds(output.getAll(), SENTINEL);
    }
}
