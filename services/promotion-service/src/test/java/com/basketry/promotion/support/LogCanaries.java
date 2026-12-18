package com.basketry.promotion.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

/**
 * For the leak tests: each logger a test turns up must have logged at least
 * one line, or a "nothing leaked" check could pass on a capture that holds
 * nothing (a shared context, a level that never applied). The tests print
 * every line as {@value #PATTERN}, so the full logger name is on it. A copy of
 * conversation-service's.
 */
public final class LogCanaries {

    /** One line per event, with the logger's full name: "LOG DEBUG org.hibernate.SQL : ...". */
    public static final String PATTERN = "LOG %level %logger : %msg%n";

    private LogCanaries() {
    }

    /** At least one captured line from a logger under each prefix. */
    public static void assertEachLogged(String output, String... prefixes) {
        List<String> loggers = output.lines()
                .filter(line -> line.startsWith("LOG "))
                .map(line -> line.split(" ", 4))
                .filter(parts -> parts.length == 4)
                .map(parts -> parts[2])
                .toList();
        for (String prefix : prefixes) {
            assertThat(loggers).as("no line from %s was captured", prefix)
                    .anyMatch(logger -> logger.equals(prefix) || logger.startsWith(prefix + "."));
        }
    }
}
