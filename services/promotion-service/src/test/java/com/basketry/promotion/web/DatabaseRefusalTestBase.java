package com.basketry.promotion.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.promotion.support.CouponApiTestBase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;

/**
 * The database refuses a coupon row for a reason the service does not expect
 * (DESIGN.md Section 3, promotion-service): a CHECK added for the test only
 * refuses a code holding {@link #SENTINEL}, so the database's own error text
 * holds it (PostgreSQL: "Failing row contains (..., code, ...)"). Admin's
 * platform coupon and a merchant's own coupon are each refused: a bare 500,
 * nothing stored; a coupon without the sentinel is still created. The
 * subclasses differ only in their log levels, each in its own context
 * (basketry.test.context), so each output capture is its own.
 */
abstract class DatabaseRefusalTestBase extends CouponApiTestBase {

    static final String SENTINEL = "UNEXPECTEDSENTINEL";

    /** The line PromotionExceptionHandler logs for each refusal: the exception's class, nothing else. */
    static final String UNEXPECTED_LINE = "com.basketry.promotion.web.PromotionExceptionHandler : Unexpected error: "
            + "org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "ck_test_no_sentinel";

    /** Creates a platform and a merchant coupon whose codes hold the sentinel, then one that does not. */
    List<String> bothRefusedByTheDatabase() throws Exception {
        jdbc.execute("ALTER TABLE coupon ADD CONSTRAINT " + CONSTRAINT + " CHECK (code NOT LIKE '%" + SENTINEL
                + "%')");
        try {
            String platform = refused(ADMIN_TOKEN, platformBody("P-" + SENTINEL));
            String merchant = refused(MERCHANT_TOKEN, merchantBody("M-" + SENTINEL));
            assertThat(coupons.count()).isZero();
            create(ADMIN_TOKEN, platformBody("SAVE10")).andExpect(status().isCreated());
            assertThat(coupons.count()).isEqualTo(1);
            return List.of(platform, merchant);
        } finally {
            jdbc.execute("ALTER TABLE coupon DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    private String refused(String token, String body) throws Exception {
        String answer = create(token, body).andExpect(status().isInternalServerError()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch(
                "{\"title\":\"Internal Server Error\",\"status\":500,\"instance\":\"/coupons\"}", answer);
        return answer;
    }

    /**
     * No line holds the sentinel, except the test's own DDL (the CHECK names
     * the sentinel; whichever logger prints that statement).
     */
    static void assertNoLineHolds(String output, String sentinel) {
        List<String> leaked = output.lines()
                .filter(line -> !line.contains("CONSTRAINT " + CONSTRAINT)
                        && !line.contains("constraint " + CONSTRAINT + " CHECK"))
                .filter(line -> line.toUpperCase(Locale.ROOT).contains(sentinel))
                .toList();
        assertThat(leaked).as("log lines that hold the refused code").isEmpty();
    }
}
