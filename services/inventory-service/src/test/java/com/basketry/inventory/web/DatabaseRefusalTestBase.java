package com.basketry.inventory.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.inventory.stock.ReservationOutcome.Reserved;
import com.basketry.inventory.support.InventoryServiceTestBase;
import com.basketry.inventory.support.TestTokens;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The database refuses a stock or reservation row (DESIGN.md Section 3,
 * inventory-service), so its own error text holds the whole row. None of it is
 * in a log line or an answer. Three ways:
 * <ul>
 *   <li>POST /stock/{productId}/adjustments refused by a CHECK the test adds;</li>
 *   <li>the same request refused only by the commit: its statement succeeds,
 *       and a deferred constraint refuses;</li>
 *   <li>a reserve refused by a CHECK, called as the listener calls it (the
 *       exception reaches the caller, and the listener retries it).</li>
 * </ul>
 *
 * <p>Rows here are only numbers and times, and with the ROOT logger at TRACE
 * Spring prints the request object, which is no leak of the database's. So no
 * sentinel is ever in a request: an adjustment sends a small delta, and only
 * the row holds the stock before and after it. The test's own SQL writes every
 * sentinel as a sum, so no line is exempt. The reserve is no HTTP request. Its
 * sentinel is the quantity, not the order: a reservation's key is set by our
 * code, and Hibernate prints such a key at TRACE (org.hibernate.orm.event;
 * DESIGN.md Section 3, inventory-service). The quantity is over the limit, so
 * the refused row is a FAILED one, and the service logs it only once stored.
 *
 * <p>The subclasses differ only in their log levels, each in its own context
 * (basketry.test.context), so each output capture is its own.
 */
abstract class DatabaseRefusalTestBase extends InventoryServiceTestBase {

    /** The digits an adjustment's sentinels start with: the stock before and after it. */
    static final String SENTINEL = "71934605011";
    /** The reserve's own sentinel. */
    static final int REFUSED_QUANTITY = 583920651;
    private static final String STOCK_BEFORE_SQL = "719346050000 + 117";
    private static final String STOCK_AFTER_SQL = "719346050000 + 114";
    private static final String REFUSED_QUANTITY_SQL = "583920600 + 51";
    private static final int DELTA = -3;

    /** PostgreSQL's words in the refusals. */
    private static final List<String> DATABASE_TEXT = List.of("Failing row contains", "violates check constraint",
            "conflicts with existing key", "conflicting key value");

    /** The line StockExceptionHandler logs for each 500: the exception's class, nothing else. */
    static final String UNEXPECTED = "Unexpected error: org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "zz_test_refusal";

    /** The stock stays as it was; then an adjustment of another product is applied. */
    String adjustmentRefusedByACheck() throws Exception {
        givenTheSentinelStock();
        jdbc.execute("ALTER TABLE stock_level ADD CONSTRAINT " + CONSTRAINT
                + " CHECK (quantity <> " + STOCK_AFTER_SQL + ")");
        try {
            return refusedAdjustment();
        } finally {
            jdbc.execute("ALTER TABLE stock_level DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /**
     * A CHECK cannot be deferred, so the constraint is an exclusion on the
     * quantity, checked at commit, and another product has that quantity
     * already. PostgreSQL's error text quotes both.
     */
    String adjustmentRefusedByTheCommit() throws Exception {
        givenTheSentinelStock();
        givenStock(43, 0);
        jdbc.execute("UPDATE stock_level SET quantity = " + STOCK_AFTER_SQL + " WHERE product_id = 43");
        jdbc.execute("ALTER TABLE stock_level ADD CONSTRAINT " + CONSTRAINT
                + " EXCLUDE USING btree (quantity WITH =) DEFERRABLE INITIALLY DEFERRED");
        try {
            return refusedAdjustment();
        } finally {
            jdbc.execute("ALTER TABLE stock_level DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /** Nothing is stored; then another order's reserve succeeds. */
    void reserveRefusedByACheck() {
        givenStock(42, 10);
        refuseTheQuantity();
        try {
            assertThatThrownBy(() -> stock.reserve(reserve(7, 42, REFUSED_QUANTITY)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(reservations.count()).isZero();
            assertThat(quantityOf(42)).isEqualTo(10);
            assertThat(outboxRows()).isEmpty();
            assertThat(stock.reserve(reserve(8, 42, 2))).isEqualTo(new Reserved());
        } finally {
            allowTheQuantity();
        }
    }

    void refuseTheQuantity() {
        jdbc.execute("ALTER TABLE stock_reservation ADD CONSTRAINT " + CONSTRAINT
                + " CHECK (quantity <> " + REFUSED_QUANTITY_SQL + ")");
    }

    void allowTheQuantity() {
        jdbc.execute("ALTER TABLE stock_reservation DROP CONSTRAINT " + CONSTRAINT);
    }

    /** Product 42 at the sentinel stock, far above the limit, where a decrease is still allowed. */
    private void givenTheSentinelStock() {
        givenStock(42, 0);
        jdbc.execute("UPDATE stock_level SET quantity = " + STOCK_BEFORE_SQL + " WHERE product_id = 42");
    }

    /** The bare 500, the stock unchanged, and an adjustment the constraint does not refuse. */
    private String refusedAdjustment() throws Exception {
        String answer = adjust(42).andExpect(status().isInternalServerError())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch("{\"title\":\"Internal Server Error\","
                + "\"status\":500,\"instance\":\"/stock/42/adjustments\"}", answer);
        assertThat(jdbc.queryForObject("SELECT quantity = " + STOCK_BEFORE_SQL
                + " FROM stock_level WHERE product_id = 42", Boolean.class)).isTrue();
        givenStock(44, 10);
        adjust(44).andExpect(status().isOk());
        assertThat(quantityOf(44)).isEqualTo(10 + DELTA);
        return answer;
    }

    private ResultActions adjust(long productId) throws Exception {
        return perform(json(bearer(post("/stock/" + productId + "/adjustments"), TestTokens.merchant(30, MERCHANT)),
                "{\"delta\":" + DELTA + "}"));
    }

    /**
     * What was logged since {@code from}, the capture's length when the test
     * began: an earlier test's failure, printed after it, is not this test's leak.
     */
    static String since(CapturedOutput output, int from) {
        return output.getAll().substring(from);
    }

    static void assertNothingOfTheRowIn(String text) {
        List<String> leaked = text.lines()
                .filter(line -> line.contains(SENTINEL) || line.contains(String.valueOf(REFUSED_QUANTITY))
                        || DATABASE_TEXT.stream().anyMatch(line::contains)).toList();
        assertThat(leaked).as("lines that hold the refused row or the database's text").isEmpty();
    }
}