package com.basketry.inventory.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggerConfiguration;
import org.springframework.boot.logging.LoggingSystem;

/**
 * For a test class that sets a log level (a copy of promotion-service's): a level
 * a test context sets stays in force for the test classes after it, which run
 * in the same JVM. So
 * the levels the class changes are recorded before its context starts and put
 * back exactly afterwards. Registered as a static {@code @RegisterExtension},
 * with every other logger the class's properties set. A log pattern cannot be
 * put back this way: such a class sets none and reads Spring Boot's default
 * line format ({@link LogLine}).
 */
public final class LogLevelsRestored implements BeforeAllCallback, AfterAllCallback {

    private final LoggingSystem logging = LoggingSystem.get(LogLevelsRestored.class.getClassLoader());
    private final List<String> changed;

    /** Each changed logger's configured level before the class (null: inherited). */
    private final Map<String, LogLevel> original = new LinkedHashMap<>();

    /** ROOT, and {@code others} as Spring Boot's logging system names them. */
    public LogLevelsRestored(String... others) {
        this.changed = Stream.concat(Stream.of(LoggingSystem.ROOT_LOGGER_NAME), Stream.of(others)).toList();
    }

    /**
     * Runs before the test context starts (Spring loads it when JUnit creates
     * the test instance), so these are the levels the class before left.
     */
    @Override
    public void beforeAll(ExtensionContext context) {
        changed.forEach(name -> original.put(name, configuredLevel(name)));
        assertThat(original.get(LoggingSystem.ROOT_LOGGER_NAME)).as("ROOT before this class's context")
                .isNotEqualTo(LogLevel.TRACE);
    }

    @Override
    public void afterAll(ExtensionContext context) {
        original.forEach(logging::setLogLevel);
        original.forEach((name, level) -> assertThat(configuredLevel(name)).as("%s restored", name).isEqualTo(level));
    }

    private LogLevel configuredLevel(String name) {
        LoggerConfiguration configuration = logging.getLoggerConfiguration(name);
        return configuration == null ? null : configuration.getConfiguredLevel();
    }
}
