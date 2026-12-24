package com.basketry.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.catalog.support.CatalogServiceTestBase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The database refuses a product row (DESIGN.md Section 3, catalog-service),
 * so its own error text holds the whole row. None of it is in a log line or an
 * answer. Three ways, each over the API:
 * <ul>
 *   <li>POST /products refused by a CHECK the test adds, at the explicit flush;</li>
 *   <li>PATCH /products/{id} refused by such a CHECK, at the commit's own flush
 *       (an update flushes nothing before it);</li>
 *   <li>POST /products refused only by the commit: its flush succeeds, and a
 *       deferred constraint refuses.</li>
 * </ul>
 * There is no lost race to test: a product's id is a sequence's, and nothing
 * else in its row is unique.
 *
 * <p>With the ROOT logger at TRACE Spring prints the request object, which is
 * no leak of the database's: product fields are public. So no sentinel is ever
 * in a request. A create sends the price {@code 90817.6}, and only the row (and
 * so the database's text, a bound value or the entity) says {@link #PRICE}; an
 * update sends only a price, and {@link #TEXT} is in the stored description.
 * The test's own SQL writes both in parts, so no line is exempt.
 *
 * <p>The subclasses differ only in their log levels, each in its own context
 * (basketry.test.context), so each output capture is its own.
 */
abstract class DatabaseRefusalTestBase extends CatalogServiceTestBase {

    static final String PRICE = "90817.60";
    static final String TEXT = "UNEXPECTEDSENTINEL";

    /** PostgreSQL's words in the three refusals. */
    private static final List<String> DATABASE_TEXT = List.of("FAILING ROW CONTAINS", "VIOLATES CHECK CONSTRAINT",
            "CONFLICTS WITH EXISTING KEY", "CONFLICTING KEY VALUE");

    /** The line CatalogExceptionHandler logs for each 500: the exception's class, nothing else. */
    static final String UNEXPECTED = "Unexpected error: org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "zz_test_refusal";

    /** Then a create the constraint does not refuse, so the constraint is what refused the first. */
    String createRefusedByACheck() throws Exception {
        jdbc.execute("ALTER TABLE product ADD CONSTRAINT " + CONSTRAINT + " CHECK (price <> 90817.5 + 0.1)");
        try {
            String answer = refused(create("90817.6"), "/products");
            assertThat(products.count()).isZero();
            create("1.00").andExpect(status().isCreated());
            return answer;
        } finally {
            jdbc.execute("ALTER TABLE product DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /** The row keeps its price, and an allowed price is applied. */
    String updateRefusedByACheck() throws Exception {
        long id = givenProduct(MERCHANT, "Tea").id();
        jdbc.execute("UPDATE product SET description = 'UNEXPECTED' || 'SENTINEL' WHERE id = " + id);
        jdbc.execute("ALTER TABLE product ADD CONSTRAINT " + CONSTRAINT + " CHECK (price <> 31.05)");
        try {
            String answer = refused(update(id, "31.05"), "/products/" + id);
            assertThat(priceOf(id)).isEqualTo("2.50");
            return answer;
        } finally {
            jdbc.execute("ALTER TABLE product DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    /**
     * A CHECK cannot be deferred, so the constraint is an exclusion on the
     * price, checked at commit, and a row with the same price is there already.
     */
    String createRefusedByTheCommit() throws Exception {
        long id = givenProduct(MERCHANT, "Tea").id();
        jdbc.execute("UPDATE product SET price = 90817.5 + 0.1 WHERE id = " + id);
        jdbc.execute("ALTER TABLE product ADD CONSTRAINT " + CONSTRAINT
                + " EXCLUDE USING btree (price WITH =) DEFERRABLE INITIALLY DEFERRED");
        try {
            String answer = refused(create("90817.6"), "/products");
            assertThat(products.count()).isOne();
            create("1.00").andExpect(status().isCreated());
            return answer;
        } finally {
            jdbc.execute("ALTER TABLE product DROP CONSTRAINT " + CONSTRAINT);
        }
    }

    private String priceOf(long id) {
        return jdbc.queryForObject("SELECT CAST(price AS VARCHAR(20)) FROM product WHERE id = ?", String.class, id);
    }

    private ResultActions create(String price) throws Exception {
        return perform(json(bearer(post("/products"), ownerToken()),
                "{\"name\":\"Coffee\",\"category\":\"Drinks\",\"price\":" + price + "}"));
    }

    private ResultActions update(long id, String price) throws Exception {
        return perform(json(bearer(patch("/products/" + id), ownerToken()), "{\"price\":" + price + "}"));
    }

    /** The bare 500, with nothing of the row. */
    private static String refused(ResultActions result, String path) throws Exception {
        String answer = result.andExpect(status().isInternalServerError())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch(
                "{\"title\":\"Internal Server Error\",\"status\":500,\"instance\":\"" + path + "\"}", answer);
        return answer;
    }

    /**
     * What was logged since {@code from}, the capture's length when the test
     * began: an earlier test's failure, printed after it, is not this test's leak.
     */
    static String since(CapturedOutput output, int from) {
        return output.getAll().substring(from);
    }

    static void assertNothingOfTheRowIn(String text) {
        List<String> leaked = text.lines().filter(line -> {
            String upper = line.toUpperCase(Locale.ROOT);
            return upper.contains(PRICE) || upper.contains(TEXT) || DATABASE_TEXT.stream().anyMatch(upper::contains);
        }).toList();
        assertThat(leaked).as("lines that hold the refused row or the database's text").isEmpty();
    }
}