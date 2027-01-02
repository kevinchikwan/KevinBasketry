package com.basketry.merchant.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.boot.logging.LoggerConfiguration;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.test.context.TestPropertySource;

/**
 * After a test class: every logger its @TestPropertySource gives a level is
 * back at its default, which is no level of its own (a copy of identity-service's). Without that the
 * level stays for the classes after it in the same JVM. A failure here is the
 * class's, not one test's.
 *
 * <p>Its place matters, not the order of the test classes. Put it in the
 * class's {@code @ExtendWith}: JUnit registers that before the static
 * {@code @RegisterExtension} fields and calls the callbacks after a class in
 * reverse, so this runs after {@link LogLevelsRestored}. An {@code @AfterAll}
 * method cannot check it: JUnit calls those before any extension's callback.
 */
public final class LogLevelsPutBackCheck implements AfterAllCallback {

    private static final String PREFIX = "logging.level.";

    @Override
    public void afterAll(ExtensionContext context) {
        LoggingSystem logging = LoggingSystem.get(LogLevelsPutBackCheck.class.getClassLoader());
        List<String> raised = Stream.of(context.getRequiredTestClass().getAnnotation(TestPropertySource.class).properties())
                .filter(property -> property.startsWith(PREFIX))
                .map(property -> property.substring(PREFIX.length(), property.indexOf('=')))
                .toList();
        assertThat(raised).as("loggers the class gives a level").isNotEmpty();

        List<String> left = raised.stream().filter(name -> configured(logging, name) != null)
                .map(name -> name + "=" + configured(logging, name)).toList();
        assertThat(left).as("log levels left behind by %s", context.getDisplayName()).isEmpty();
    }

    private static Object configured(LoggingSystem logging, String name) {
        LoggerConfiguration configuration = logging.getLoggerConfiguration(name);
        return configuration == null ? null : configuration.getConfiguredLevel();
    }
}
