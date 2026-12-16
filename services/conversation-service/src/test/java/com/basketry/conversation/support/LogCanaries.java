package com.basketry.conversation.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

/**
 * For the leak tests: each logger a test turns up must have logged at least
 * one line, or a "nothing leaked" check could pass on a capture that holds
 * nothing (a shared context, a level that never applied). The tests print
 * every line as {@value #PATTERN}, so the full logger name is on it.
 */
public final class LogCanaries {

    /** One line per event, with the logger's full name: "LOG DEBUG org.hibernate.SQL : ...". */
    public static final String PATTERN = "LOG %level %logger : %msg%n";

    private LogCanaries() {
    }

    /** At least one captured line from a logger under each prefix. */
    public static void assertEachLogged(String output, String... prefixes) {
        List<String> lines = output.lines().filter(line -> line.startsWith("LOG ")).toList();
        for (String prefix : prefixes) {
            assertThat(lines).as("no line from %s was captured", prefix)
                    .anyMatch(line -> Arrays.asList(line.split(" ", 4)).size() == 4
                            && (line.split(" ", 4)[2].equals(prefix) || line.split(" ", 4)[2].startsWith(prefix + ".")));
        }
    }
}
