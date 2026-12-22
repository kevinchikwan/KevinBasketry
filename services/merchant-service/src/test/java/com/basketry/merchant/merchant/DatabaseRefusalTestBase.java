package com.basketry.merchant.merchant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.merchant.support.MerchantServiceTestBase;
import com.basketry.merchant.support.TestTokens;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The database refuses a merchant row at onboarding (DESIGN.md Section 3,
 * merchant-service), so its own error text holds the login email
 * ({@link #SENTINEL} in it) and, for a refused row, the whole row. Neither is in
 * a log line or an answer; nor is the initial password
 * ({@link #PASSWORD_SENTINEL}), which is only passed on to identity-service.
 * Three ways, each through POST /merchants:
 * <ul>
 *   <li>a CHECK added for the test refuses a login email holding the sentinel:
 *       a bare 500 (no merchant holds the email, so the refusal is not
 *       LOGIN_EMAIL_IN_USE), nothing stored, identity-service never called;</li>
 *   <li>a lost race on a duplicate login email: the check is made to miss a
 *       merchant that is there, so the unique constraint refuses the insert (the
 *       409 LOGIN_EMAIL_IN_USE, as it should be);</li>
 *   <li>a row refused only by the commit: a bare 500.</li>
 * </ul>
 * The subclasses differ only in their log levels, each in its own context
 * (basketry.test.context), so each output capture is its own.
 */
abstract class DatabaseRefusalTestBase extends MerchantServiceTestBase {

    static final String SENTINEL = "UNEXPECTEDSENTINEL";

    /** Passes identity-service's policy; compared case-insensitively, as the email. */
    static final String PASSWORD = "Pl41nSentinel!";
    static final String PASSWORD_SENTINEL = "PL41NSENTINEL";

    /** The line MerchantExceptionHandler logs for each 500: the exception's class, nothing else. */
    static final String UNEXPECTED = "Unexpected error: org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "ck_test_no_sentinel";
    private static final String DEFERRED = "ex_test_deferred";

    @MockitoSpyBean
    MerchantRepository spiedMerchants;

    /** Onboards a merchant whose login email holds the sentinel; then one whose email does not. */
    String refusedByACheck() throws Exception {
        jdbc.execute("ALTER TABLE merchant ADD CONSTRAINT " + CONSTRAINT + " CHECK (login_email NOT LIKE '%"
                + SENTINEL.toLowerCase(Locale.ROOT) + "%')");
        try {
            String answer = answer(onboard("shop-" + SENTINEL + "@example.com")
                    .andExpect(status().isInternalServerError()));
            assertBareInternalServerError(answer);
            assertThat(merchants.count()).isZero();
            identityLinks(HttpStatus.CREATED, "CREATED");
            onboard("shop@example.com").andExpect(status().isCreated());
            assertThat(merchants.count()).isOne();
            return answer;
        } finally {
            jdbc.execute("ALTER TABLE merchant DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /**
     * Two onboardings with one login email at once: ours checked before the
     * other's insert, so it does not see it, and the unique constraint refuses
     * ours. The race is made deterministic: the first lookup is made to miss.
     */
    String lostRaceOnTheLoginEmail() throws Exception {
        String email = "race-" + SENTINEL.toLowerCase(Locale.ROOT) + "@example.com";
        savePending(email);
        doReturn(Optional.empty()).doAnswer(mockingDetails(spiedMerchants).getMockCreationSettings().getDefaultAnswer())
                .when(spiedMerchants).findByLoginEmail(email);

        String answer = answer(onboard(email).andExpect(status().isConflict()));
        assertThat(merchants.count()).isOne();
        return answer;
    }

    /**
     * An onboarding refused only by the commit: its explicit flush succeeds. A
     * CHECK cannot be deferred, so the constraint is an exclusion on the login
     * email's first 20 characters, checked at commit, and a row with the same
     * 20 is there already. PostgreSQL's error text quotes them. The seed is
     * written in parts, so no statement of the test itself holds the sentinel.
     */
    String refusedByTheCommit() throws Exception {
        jdbc.execute("INSERT INTO merchant (id, merchant_code, name, category, kyc_verified, active,"
                + " commission_rate, login_email, account_link_status, created_at)"
                + " VALUES (nextval('merchant_id_seq'), 'MCH-SEED', 'Seed', 'Food', TRUE, TRUE, 5.00,"
                + " 'x-unexpected' || 'sentinel-1@example.com', 'PENDING', CURRENT_TIMESTAMP)");
        jdbc.execute("ALTER TABLE merchant ADD CONSTRAINT " + DEFERRED
                + " EXCLUDE USING btree ((left(login_email, 20)) WITH =) DEFERRABLE INITIALLY DEFERRED");
        try {
            String answer = answer(onboard("x-" + SENTINEL + "-2@example.com")
                    .andExpect(status().isInternalServerError()));
            assertBareInternalServerError(answer);
            assertThat(merchants.count()).isOne();
            identityLinks(HttpStatus.CREATED, "CREATED");
            onboard("shop@example.com").andExpect(status().isCreated());
            assertThat(merchants.count()).isEqualTo(2);
            return answer;
        } finally {
            jdbc.execute("ALTER TABLE merchant DROP CONSTRAINT " + DEFERRED);
        }
    }

    private ResultActions onboard(String loginEmail) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Corner Shop");
        body.put("category", "Groceries");
        body.put("kycVerified", true);
        body.put("commissionRate", new BigDecimal("5.00"));
        body.put("loginEmail", loginEmail);
        body.put("initialPassword", PASSWORD);
        return mockMvc.perform(bearer(post("/merchants"), TestTokens.admin())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)));
    }

    private static String answer(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static void assertBareInternalServerError(String answer) {
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch(
                "{\"title\":\"Internal Server Error\",\"status\":500,\"instance\":\"/merchants\"}", answer);
    }

    /**
     * What was logged since {@code from}, the capture's length when the test
     * began: an earlier test's failure, printed after it (MockMvc prints the
     * failed test's requests, bodies included), is not this test's leak.
     */
    static String since(CapturedOutput output, int from) {
        return output.getAll().substring(from);
    }

    /** Neither the login email nor the initial password. */
    static void assertNothingSecretIn(String answer) {
        assertThat(answer.toUpperCase(Locale.ROOT)).doesNotContain(SENTINEL).doesNotContain(PASSWORD_SENTINEL);
    }

    /**
     * No line holds the sentinel, except the test's own DDL (the CHECK names
     * it; whichever logger prints that statement), nor the initial password.
     */
    static void assertNoLineHoldsASecret(String output) {
        List<String> leaked = output.lines()
                .filter(line -> !line.contains("CONSTRAINT " + CONSTRAINT)
                        && !line.contains("constraint " + CONSTRAINT + " CHECK"))
                .filter(line -> {
                    String upper = line.toUpperCase(Locale.ROOT);
                    return upper.contains(SENTINEL) || upper.contains(PASSWORD_SENTINEL);
                })
                .toList();
        assertThat(leaked).as("log lines that hold the login email or the initial password").isEmpty();
    }
}
