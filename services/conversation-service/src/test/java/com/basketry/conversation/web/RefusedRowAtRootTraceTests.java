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
 * Only in postgresTest: PostgreSQL refuses a row holding a message body, with
 * the ROOT logger at TRACE, so every logger nobody has listed logs at its
 * most detailed. The body is in no line but the test's own DDL. This is the
 * alarm for loggers neither DESIGN nor application.yml names (a new library,
 * an upgrade that moves a category). Only application.yml's own pins hold
 * here: a setting for the exact name is the only thing that overrides them.
 * Its own context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=refused-row-root-trace"})
class RefusedRowAtRootTraceTests extends DatabaseRefusalTestBase {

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
        bothRefusedByTheDatabase();

        // Without these the check below would pass on an empty capture.
        assertThat(output.getAll()).contains(UNEXPECTED_LINE);
        assertThat(output.getAll().lines().filter(line -> line.startsWith("LOG TRACE ")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        LogCanaries.assertEachLogged(output.getAll(), "org.springframework.web", "org.springframework.security",
                "org.springframework.orm", "org.hibernate", "com.zaxxer.hikari", "com.basketry");
        assertNoLineHolds(output.getAll(), SENTINEL);
    }
}
