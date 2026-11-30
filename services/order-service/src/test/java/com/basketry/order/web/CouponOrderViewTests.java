package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.basketry.order.checkout.CheckoutCommand;
import com.basketry.order.checkout.CheckoutCommand.CheckoutLine;
import com.basketry.order.checkout.TestFingerprints;
import com.basketry.order.config.FingerprintKey;
import com.basketry.order.order.Amounts.PricedLine;
import com.basketry.order.order.OrderPlacement.Placed;
import com.basketry.order.outbox.OrderRequests;
import com.basketry.order.support.TestTokens;
import com.basketry.order.support.WebTestBase;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The views of an order with a coupon (DESIGN.md Section 3, order-service;
 * ROADMAP A9). Both carts name product 43 of merchant 5 first, then product
 * 42 of merchant 3, so the merchants are not in merchantId order:
 *
 * <ul>
 *   <li>partly comped: 42 at 25.50 and 43 at 0.01, discounts 19.99 and 0.01
 *       (the golden coupon event's figures): merchant 3 charged 5.51, merchant
 *       5 comped;</li>
 *   <li>fully comped: 42 at 2.00 and 43 at 3.00, both discounted in full.</li>
 * </ul>
 *
 * <p>Checkout refuses a coupon until A9's last commit, so these orders are
 * placed as checkout's last step places them, and the 202 is the buyer view
 * of exactly the objects that step returns. The 200 replay is a real one over
 * HTTP: the order is stored with the fingerprint of a coupon-less request
 * with the same key, and a replay answers only from the stored rows.
 */
class CouponOrderViewTests extends WebTestBase {

    private static final long COMPED_MERCHANT = 5;
    private static final long PRODUCT_42 = 42;
    private static final long PRODUCT_43 = 43;
    private static final String KEY = "key-coupon-0001";
    private static final String REPLAY_BODY = "{\"lines\":[{\"productId\":43,\"quantity\":1},"
            + "{\"productId\":42,\"quantity\":1}],\"cardNumber\":\"" + CARD + "\",\"expectedTotal\":1.00}";
    private static final Pattern MERCHANT_FIGURES = Pattern.compile(
            "\\{\"merchantId\":(\\d+),\"subtotal\":([0-9.]+),\"discount\":([0-9.]+),\"amount\":([0-9.]+)");

    @Autowired
    private FingerprintKey fingerprintKey;

    private Placed partlyComped() {
        return place("SAVE20", Map.of(MERCHANT, "19.99", COMPED_MERCHANT, "0.01"), "0.01", "25.50");
    }

    private Placed fullyComped() {
        return place("FREE100", Map.of(MERCHANT, "2.00", COMPED_MERCHANT, "3.00"), "3.00", "2.00");
    }

    private Placed place(String couponCode, Map<Long, String> discounts, String price43, String price42) {
        CheckoutCommand replay = new CheckoutCommand(KEY,
                List.of(new CheckoutLine(PRODUCT_43, 1L), new CheckoutLine(PRODUCT_42, 1L)), null, CARD,
                new BigDecimal("1.00"));
        return placed(KEY, TestFingerprints.of(fingerprintKey, replay), couponCode, discounts,
                new PricedLine(PRODUCT_43, COMPED_MERCHANT, "Product 43", new BigDecimal(price43), 1),
                new PricedLine(PRODUCT_42, MERCHANT, "Product 42", new BigDecimal(price42), 1));
    }

    private String created(Placed placed) throws Exception {
        return json.writeValueAsString(OrderViews.buyer(placed.order(), placed.charges(), placed.lines()));
    }

    private String replayed() throws Exception {
        MockHttpServletResponse response = postCheckout(BUYER_JWT, KEY, REPLAY_BODY).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString();
    }

    private String read(String token, Placed placed) throws Exception {
        MockHttpServletResponse response = mvc.perform(bearer(get("/orders/{reference}",
                placed.order().getOrderReference()), token)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString().replace(placed.order().getOrderReference(), "REF");
    }

    private String succeededEvent(Placed placed) {
        return rows(placed.order().getId(), OrderRequests.SUCCEEDED_TOPIC).getFirst().getPayload();
    }

    /** Each merchant's id, subtotal, discount and amount, as the JSON writes them, in the order given. */
    private static List<String> figures(String body) {
        List<String> merchants = new ArrayList<>();
        Matcher merchant = MERCHANT_FIGURES.matcher(body);
        while (merchant.find()) {
            merchants.add(merchant.group(1) + " " + merchant.group(2) + " " + merchant.group(3) + " "
                    + merchant.group(4));
        }
        return merchants;
    }

    /**
     * Partly comped: the 202, the 200 replay, the GET before and after the
     * order succeeds, and order.succeeded agree on every merchant's subtotal,
     * discount and amount, in merchantId order, merchant 5 comped. Mutation:
     * comped merchants left out of the buyer view.
     */
    @Test
    void aPartlyCompedOrderAgreesEverywhere() throws Exception {
        Placed placed = partlyComped();
        long id = placed.order().getId();
        List<String> expected = List.of("3 25.50 19.99 5.51", "5 0.01 0.01 0.00");

        assertThat(figures(created(placed))).isEqualTo(expected);
        assertThat(figures(replayed())).isEqualTo(expected);
        assertThat(figures(read(BUYER_JWT, placed))).isEqualTo(expected);
        reserved(id, PRODUCT_42);
        reserved(id, PRODUCT_43);
        charged(id, MERCHANT);
        assertThat(orderOf(id).getStatus()).hasToString("SUCCEEDED");
        assertThat(figures(read(BUYER_JWT, placed))).isEqualTo(expected);
        assertThat(figures(succeededEvent(placed))).isEqualTo(expected);
    }

    /**
     * Fully comped: no charge leg at all, and still every merchant with its
     * subtotal, a discount of the whole subtotal and 0.00 everywhere.
     * Mutation: a comped merchant's subtotal shown as its amount (0.00) in the
     * buyer view.
     */
    @Test
    void aFullyCompedOrderAgreesEverywhere() throws Exception {
        Placed placed = fullyComped();
        long id = placed.order().getId();
        List<String> expected = List.of("3 2.00 2.00 0.00", "5 3.00 3.00 0.00");

        assertThat(placed.charges()).isEmpty();
        assertThat(figures(created(placed))).isEqualTo(expected);
        assertThat(figures(replayed())).isEqualTo(expected);
        assertThat(figures(read(BUYER_JWT, placed))).isEqualTo(expected);
        reserved(id, PRODUCT_42);
        reserved(id, PRODUCT_43);
        assertThat(orderOf(id).getStatus()).hasToString("SUCCEEDED");
        assertThat(figures(read(BUYER_JWT, placed))).isEqualTo(expected);
        assertThat(figures(succeededEvent(placed))).isEqualTo(expected);
    }

    /**
     * The buyer's whole answer: a comped merchant has no charge, so no status
     * and no reasonCode; its lines carry the reservation's state. Mutation: a
     * comped merchant shown as REQUESTED.
     */
    @Test
    void theBuyerSeesACompedMerchantWithoutAStatus() throws Exception {
        Placed placed = partlyComped();

        assertThat(read(BUYER_JWT, placed)).isEqualTo("{\"reference\":\"REF\",\"status\":\"PENDING\","
                + "\"totalAmount\":5.51,\"couponCode\":\"SAVE20\",\"createdAt\":\"2026-11-13T10:00:00Z\","
                + "\"merchants\":["
                + "{\"merchantId\":3,\"subtotal\":25.50,\"discount\":19.99,\"amount\":5.51,\"status\":\"REQUESTED\","
                + "\"reasonCode\":null},"
                + "{\"merchantId\":5,\"subtotal\":0.01,\"discount\":0.01,\"amount\":0.00,\"status\":null,"
                + "\"reasonCode\":null}],"
                + "\"lines\":["
                + "{\"productId\":42,\"merchantId\":3,\"productName\":\"Product 42\",\"unitPrice\":25.50,\"quantity\":1,"
                + "\"lineAmount\":25.50,\"status\":\"REQUESTED\",\"reasonCode\":null},"
                + "{\"productId\":43,\"merchantId\":5,\"productName\":\"Product 43\",\"unitPrice\":0.01,\"quantity\":1,"
                + "\"lineAmount\":0.01,\"status\":\"REQUESTED\",\"reasonCode\":null}]}");
    }

    /**
     * The comped merchant reads its order with a null charge and its own line;
     * the charged one sees its leg with the discount. Mutation: the merchant
     * view's leg not filtered by merchant (the comped one shown merchant 3's).
     */
    @Test
    void aCompedMerchantReadsItsOrderWithoutACharge() throws Exception {
        Placed placed = partlyComped();

        assertThat(read(TestTokens.merchant(31, COMPED_MERCHANT), placed)).isEqualTo("{\"reference\":\"REF\","
                + "\"status\":\"PENDING\",\"buyerAccountId\":12,\"createdAt\":\"2026-11-13T10:00:00Z\",\"charge\":null,"
                + "\"lines\":[{\"productId\":43,\"productName\":\"Product 43\",\"unitPrice\":0.01,\"quantity\":1,"
                + "\"lineAmount\":0.01,\"status\":\"REQUESTED\",\"reasonCode\":null}]}");
        assertThat(read(TestTokens.merchant(30, MERCHANT), placed)).contains("\"charge\":{\"subtotal\":25.50,"
                + "\"discount\":19.99,\"amount\":5.51,\"commissionRate\":5.00,\"commission\":0.28,");
    }

    /**
     * In the comped merchant's list its own amount is 0.00, one line.
     * Mutation: 0 instead of 0.00 for a merchant without a leg.
     */
    @Test
    void aCompedMerchantsListShowsZero() throws Exception {
        partlyComped();

        String page = mvc.perform(bearer(get("/orders?view=merchant"), TestTokens.merchant(31, COMPED_MERCHANT)))
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("\"totalAmount\":0.00,").contains("\"lineCount\":1");
    }

    /**
     * Admin sees the rows as stored: one leg (merchant 3, with its discount),
     * no row for the comped merchant, both lines. Mutation: Admin's discount
     * shown as 0.00.
     */
    @Test
    void adminSeesTheStoredRows() throws Exception {
        Placed placed = partlyComped();

        assertThat(read(TestTokens.admin(), placed))
                .contains("\"totalAmount\":5.51,\"couponCode\":\"SAVE20\",")
                .contains("\"merchants\":[{\"merchantId\":3,\"subtotal\":25.50,\"discount\":19.99,\"amount\":5.51,"
                        + "\"commissionRate\":5.00,\"commission\":0.28,\"status\":\"REQUESTED\",\"reasonCode\":null,"
                        + "\"transactionRef\":null,\"resends\":0,\"compensationDueAt\":null}],\"lines\":[")
                .contains("{\"productId\":43,\"merchantId\":5,");
    }
}
