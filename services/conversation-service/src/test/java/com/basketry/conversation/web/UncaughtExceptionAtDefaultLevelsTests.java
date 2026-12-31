package com.basketry.conversation.web;

import com.basketry.conversation.support.LogCanaries;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * The catch-all at the levels the service runs with (no logger turned up), on
 * H2 and in postgresTest. Its own context (basketry.test.context). Mutations,
 * each failing both tests: the catch-all handler removed (the exception leaves
 * MockMvc unanswered); it logs the exception's message instead of its class.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=uncaught-default-levels"})
class UncaughtExceptionAtDefaultLevelsTests extends UncaughtExceptionTestBase {

    @Test
    void anExceptionBeforeTheControllerIsLoggedByClassOnly(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        anExceptionBeforeTheController();

        assertLoggedByClassOnly(output.getAll().substring(from), BEFORE_THE_CONTROLLER);
    }

    @Test
    void anErrorFromTheServiceIsLoggedByClassOnly(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        anErrorFromTheService();

        assertLoggedByClassOnly(output.getAll().substring(from), AN_ERROR);
    }
}
