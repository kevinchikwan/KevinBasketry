package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.WebTestBase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;

/**
 * The database refuses a row with a message body in flight (DESIGN.md Section
 * 3, conversation-service, Logging): a CHECK added for the test only refuses a
 * body holding {@link #SENTINEL}, so the database's own error text holds it
 * (PostgreSQL: "Failing row contains (..., body, ...)"; H2 2.x names only the
 * constraint). Opening a thread and adding to one are each refused, at the
 * insert by that CHECK, or only at the commit by a deferred constraint: a bare
 * 500, nothing stored. The subclasses differ only in their log levels, each in its
 * own context (basketry.test.context), so each output capture is its own.
 */
abstract class DatabaseRefusalTestBase extends WebTestBase {

    static final String SENTINEL = "UNEXPECTEDSENTINEL";

    /** The line MessageController logs for each refusal: the exception's class, nothing else. */
    static final String UNEXPECTED_LINE = "com.basketry.conversation.web.MessageController : Unexpected error: "
            + "org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "ck_test_no_sentinel";
    private static final String DEFERRED = "ex_test_deferred";

    /** Opens a thread and adds to one, each with the sentinel in the body; the answers to both. */
    List<String> bothRefusedByTheDatabase() throws Exception {
        jdbc.execute("ALTER TABLE message ADD CONSTRAINT " + CONSTRAINT + " CHECK (body NOT LIKE '%" + SENTINEL
                + "%')");
        try {
            givenTheOrder();
            String opening = refused("Hello " + SENTINEL);
            assertThat(threads()).isZero();
            send(BUYER_JWT, body("Hello")).andExpect(status().isCreated());
            String adding = refused("Again " + SENTINEL);
            assertThat(messages()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT message_count FROM thread", Integer.class)).isEqualTo(1);
            return List.of(opening, adding);
        } finally {
            jdbc.execute("ALTER TABLE message DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /**
     * PostgreSQL only: adds to a thread and opens one, each refused only by the
     * commit; the service's explicit flush succeeds. A CHECK cannot be
     * deferred, so the constraint is an exclusion on the body's first 20
     * characters, checked at commit, and a message with the same 20 is there
     * already. PostgreSQL's error text quotes them.
     */
    void bothRefusedByTheCommit() throws Exception {
        givenTheOrder();
        send(BUYER_JWT, body("x-" + SENTINEL + " one")).andExpect(status().isCreated());
        jdbc.execute("ALTER TABLE message ADD CONSTRAINT " + DEFERRED
                + " EXCLUDE USING btree ((left(body, 20)) WITH =) DEFERRABLE INITIALLY DEFERRED");
        try {
            refused("x-" + SENTINEL + " two");
            assertThat(messages()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT message_count FROM thread", Integer.class)).isEqualTo(1);
            refused(OTHER_MERCHANT, "x-" + SENTINEL + " three");
            assertThat(threads()).isEqualTo(1);
            assertThat(messages()).isEqualTo(1);
            send(BUYER_JWT, body("Hello")).andExpect(status().isCreated());
        } finally {
            jdbc.execute("ALTER TABLE message DROP CONSTRAINT " + DEFERRED);
        }
    }

    String refused(String text) throws Exception {
        return refused(MERCHANT, text);
    }

    private String refused(long merchantId, String text) throws Exception {
        String answer = send(BUYER_JWT, REFERENCE, Long.toString(merchantId), body(text))
                .andExpect(status().isInternalServerError()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch("{\"title\":\"Internal Server Error\","
                + "\"status\":500,\"instance\":\"/orders/ORD-ABCDEFGHIJKLMNOPQRST/threads/" + merchantId
                + "/messages\"}", answer);
        return answer;
    }

    /**
     * What was logged since {@code from}, the capture's length when the test
     * began: an earlier test's failure, printed after it (MockMvc prints the
     * failed test's requests, bodies included), is not this test's leak.
     */
    static String since(CapturedOutput output, int from) {
        return output.getAll().substring(from);
    }

    /**
     * No line holds a sentinel, except the test's own DDL (the CHECK names
     * the sentinel; whichever logger prints that statement).
     */
    static void assertNoLineHolds(String output, String... sentinels) {
        List<String> leaked = output.lines()
                .filter(line -> !line.contains("CONSTRAINT " + CONSTRAINT)
                        && !line.contains("constraint " + CONSTRAINT + " CHECK"))
                .filter(line -> {
                    String upper = line.toUpperCase(Locale.ROOT);
                    for (String sentinel : sentinels) {
                        if (upper.contains(sentinel)) {
                            return true;
                        }
                    }
                    return false;
                })
                .toList();
        assertThat(leaked).as("log lines that hold a body").isEmpty();
    }
}
