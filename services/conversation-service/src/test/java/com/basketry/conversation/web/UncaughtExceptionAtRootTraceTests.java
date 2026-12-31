package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.LogCanaries;
import com.basketry.conversation.support.LogLevelsRestored;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * The catch-all with the ROOT logger at TRACE, so every logger nobody has
 * listed logs at its most detailed, on H2 and in postgresTest. ROOT is put
 * back afterwards (LogLevelsRestored). Its own context
 * (basketry.test.context). Mutations, each removing one of application.yml's
 * lines and failing both tests: org.springframework.web.method.HandlerMethod
 * (the exception as the catch-all's argument, at TRACE);
 * ExceptionHandlerExceptionResolver ("Resolved [...]" with the exception's
 * message, at DEBUG).
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=uncaught-root-trace"})
class UncaughtExceptionAtRootTraceTests extends UncaughtExceptionTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored();

    @Test
    void noLoggerAtTraceQuotesAnExceptionBeforeTheController(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        anExceptionBeforeTheController();

        assertTheCaptureIsAtTrace(output.getAll().substring(from));
        assertLoggedByClassOnly(output.getAll().substring(from), BEFORE_THE_CONTROLLER);
    }

    @Test
    void noLoggerAtTraceQuotesAnErrorFromTheService(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        anErrorFromTheService();

        assertTheCaptureIsAtTrace(output.getAll().substring(from));
        assertLoggedByClassOnly(output.getAll().substring(from), AN_ERROR);
    }

    private static void assertTheCaptureIsAtTrace(String logged) {
        assertThat(logged.lines().filter(line -> line.startsWith("LOG TRACE "))).as("TRACE lines captured")
                .isNotEmpty();
        LogCanaries.assertEachLogged(logged, "org.springframework.web", "org.springframework.security");
    }
}
