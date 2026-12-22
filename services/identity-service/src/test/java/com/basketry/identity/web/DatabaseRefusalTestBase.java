package com.basketry.identity.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.identity.account.AccountRegistrationService;
import com.basketry.identity.account.AccountRepository;
import com.basketry.identity.config.InternalApiKey;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The database refuses an account row (DESIGN.md Section 3, identity-service),
 * so its own error text holds an email ({@link #SENTINEL} in it) and, for a
 * refused row, the whole row: PostgreSQL's "Failing row contains (...)" cuts
 * each value at 64 bytes, and a BCrypt hash is 60. Neither is in a log line or
 * an answer; neither is the plaintext password ({@link #PASSWORD_SENTINEL}).
 * Three ways, each through the real endpoints:
 * <ul>
 *   <li>a CHECK added for the test refuses an email holding the sentinel: a
 *       registration is then a 409 (EmailAlreadyRegisteredException takes
 *       every refusal of the insert; an F item, left as it is), a merchant link
 *       a bare 500 (its retry is refused again), nothing stored;</li>
 *   <li>a lost race on a duplicate email: the registration's check is made to
 *       miss an account that is there, so the unique constraint refuses the
 *       insert (a 409, as it should be);</li>
 *   <li>a row refused only by the commit: a bare 500.</li>
 * </ul>
 * The subclasses differ only in their log levels, each in its own context
 * (basketry.test.context), so each output capture is its own.
 */
@SpringBootTest(properties = "basketry.internal.api-key=" + DatabaseRefusalTestBase.KEY)
@AutoConfigureMockMvc
abstract class DatabaseRefusalTestBase {

    static final String KEY = "test-only-internal-key-not-a-secret-000";
    static final String SENTINEL = "UNEXPECTEDSENTINEL";

    /** Passes the policy (at most 15 characters); compared case-insensitively, as the email. */
    static final String PASSWORD = "Pl41nSentinel!";
    static final String PASSWORD_SENTINEL = "PL41NSENTINEL";

    /** A BCrypt hash as Spring Security's encoder writes it: "$2a$10$" and 53 characters. */
    static final Pattern BCRYPT_HASH = Pattern.compile("\\$2[abxy]?\\$\\d{2}\\$[./A-Za-z0-9]{53}");

    /** The line IdentityExceptionHandler logs for each 500: the exception's class, nothing else. */
    static final String UNEXPECTED = "Unexpected error: org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "ck_test_no_sentinel";
    private static final String DEFERRED = "ex_test_deferred";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbc;

    @MockitoSpyBean
    AccountRepository accounts;

    @Autowired
    AccountRegistrationService registrationService;

    @BeforeEach
    void clearAccounts() {
        accounts.deleteAll();
    }

    /** Registers and links an email that holds the sentinel; then links one that does not. */
    List<String> refusedByACheck() throws Exception {
        jdbc.execute("ALTER TABLE account ADD CONSTRAINT " + CONSTRAINT + " CHECK (email NOT LIKE '%"
                + SENTINEL.toLowerCase(Locale.ROOT) + "%')");
        try {
            String registered = answer(register("buyer-" + SENTINEL + "@example.com")
                    .andExpect(status().isConflict()));
            String linked = answer(link("shop-" + SENTINEL + "@example.com", 7)
                    .andExpect(status().isInternalServerError()));
            assertBareInternalServerError(linked, "/internal/accounts/merchant-link");
            assertThat(accounts.count()).isZero();
            link("shop@example.com", 8).andExpect(status().isCreated());
            assertThat(accounts.count()).isOne();
            return List.of(registered, linked);
        } finally {
            jdbc.execute("ALTER TABLE account DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /**
     * Two registrations of one email at once: ours checked before the other's
     * insert, so it does not see it, and the unique constraint refuses ours.
     * The race is made deterministic: the check is made to miss.
     */
    String lostRaceOnTheEmail() throws Exception {
        String email = "race-" + SENTINEL.toLowerCase(Locale.ROOT) + "@example.com";
        registrationService.registerBuyer(email, PASSWORD);
        doReturn(false).when(accounts).existsByEmail(email);

        String answer = answer(register(email).andExpect(status().isConflict()));
        assertThat(accounts.count()).isOne();
        return answer;
    }

    /**
     * A registration refused only by the commit: its explicit flush succeeds.
     * A CHECK cannot be deferred, so the constraint is an exclusion on the
     * email's first 20 characters, checked at commit, and a row with the same
     * 20 is there already. PostgreSQL's error text quotes them ("Key
     * (...)=(x-unexpectedsentinel) conflicts with existing key"). The seed is
     * written in parts, so no statement of the test itself holds the sentinel.
     */
    String refusedByTheCommit() throws Exception {
        jdbc.execute("INSERT INTO account (email, password_hash, created_at)"
                + " VALUES ('x-unexpected' || 'sentinel-1@example.com', 'not-a-hash', CURRENT_TIMESTAMP)");
        jdbc.execute("ALTER TABLE account ADD CONSTRAINT " + DEFERRED
                + " EXCLUDE USING btree ((left(email, 20)) WITH =) DEFERRABLE INITIALLY DEFERRED");
        try {
            String answer = answer(register("x-" + SENTINEL + "-2@example.com")
                    .andExpect(status().isInternalServerError()));
            assertBareInternalServerError(answer, "/accounts/register");
            assertThat(accounts.count()).isOne();
            register("buyer@example.com").andExpect(status().isCreated());
            assertThat(accounts.count()).isEqualTo(2);
            return answer;
        } finally {
            jdbc.execute("ALTER TABLE account DROP CONSTRAINT " + DEFERRED);
        }
    }

    private ResultActions register(String email) throws Exception {
        return mockMvc.perform(post("/accounts/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s"}
                        """.formatted(email, PASSWORD)));
    }

    private ResultActions link(String email, long merchantId) throws Exception {
        return mockMvc.perform(post("/internal/accounts/merchant-link")
                .header(InternalApiKey.HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "merchantId": %d, "initialPassword": "%s"}
                        """.formatted(email, merchantId, PASSWORD)));
    }

    private static String answer(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static void assertBareInternalServerError(String answer, String path) {
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch(
                "{\"title\":\"Internal Server Error\",\"status\":500,\"instance\":\"" + path + "\"}", answer);
    }

    /**
     * What was logged since {@code from}, the capture's length when the test
     * began: an earlier test's failure, printed after it (MockMvc prints the
     * failed test's requests, bodies included), is not this test's leak.
     */
    static String since(CapturedOutput output, int from) {
        return output.getAll().substring(from);
    }

    /** Neither the email, nor the plaintext password, nor a password hash. */    static void assertNothingSecretIn(String answer) {
        String upper = answer.toUpperCase(Locale.ROOT);
        assertThat(upper).doesNotContain(SENTINEL).doesNotContain(PASSWORD_SENTINEL);
        assertThat(BCRYPT_HASH.matcher(answer).find()).as("a password hash in the answer").isFalse();
    }

    /**
     * No line holds the sentinel, except the test's own DDL (the CHECK names
     * it; whichever logger prints that statement), nor the plaintext password,
     * nor a password hash.
     */
    static void assertNoLineHoldsASecret(String output) {
        List<String> leaked = output.lines()
                .filter(line -> !line.contains("CONSTRAINT " + CONSTRAINT)
                        && !line.contains("constraint " + CONSTRAINT + " CHECK"))
                .filter(line -> {
                    String upper = line.toUpperCase(Locale.ROOT);
                    return upper.contains(SENTINEL) || upper.contains(PASSWORD_SENTINEL)
                            || BCRYPT_HASH.matcher(line).find();
                })
                .toList();
        assertThat(leaked).as("log lines that hold the email, the password or a password hash").isEmpty();
    }
}
