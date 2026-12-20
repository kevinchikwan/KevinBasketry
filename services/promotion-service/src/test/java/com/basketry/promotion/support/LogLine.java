package com.basketry.promotion.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The level and logger of a line in Spring Boot's default console format, for
 * the tests that check what was logged without setting a pattern of their own
 * ({@link LogLevelsRestored} says why).
 */
public record LogLine(String level, String logger) {

    /**
     * Spring Boot's default console line: time, level, pid, "---", the
     * application and thread in brackets, the logger (its leading segments
     * shortened to one letter when the name is long), " : ", the message.
     */
    private static final Pattern LINE =
            Pattern.compile("^\\S+\\s+(TRACE|DEBUG|INFO|WARN|ERROR)\\s+\\d+ --- \\[[^\\]]*\\] \\[[^\\]]*\\] (\\S+)\\s+: ");

    /** The log lines of a captured output; anything else in it is left out. */
    public static List<LogLine> in(String output) {
        return output.lines().map(LINE::matcher).filter(Matcher::find)
                .map(matcher -> new LogLine(matcher.group(1), matcher.group(2))).toList();
    }

    /** At least one line from a logger under each prefix: a "nothing leaked" check on an empty capture proves nothing. */
    public static void assertEachLogged(List<LogLine> lines, String... prefixes) {
        for (String prefix : prefixes) {
            assertThat(lines).as("no line from %s was captured", prefix).anyMatch(line -> line.isUnder(prefix));
        }
    }

    /**
     * Whether the logger is {@code prefix} or under it. Spring Boot prints a
     * long name with its leading segments cut to their first letter
     * ("o.postgresql.core.v3.QueryExecutorImpl"), so a one-letter segment
     * matches a segment of the prefix that starts with it.
     */
    public boolean isUnder(String prefix) {
        String[] printed = logger.split("\\.");
        String[] wanted = prefix.split("\\.");
        if (printed.length < wanted.length) {
            return false;
        }
        for (int i = 0; i < wanted.length; i++) {
            boolean shortened = printed[i].length() == 1 && i < printed.length - 1;
            if (!(printed[i].equals(wanted[i]) || shortened && wanted[i].startsWith(printed[i]))) {
                return false;
            }
        }
        return true;
    }
}
