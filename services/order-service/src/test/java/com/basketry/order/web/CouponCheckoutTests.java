package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.order.order.MerchantCharge;
import com.basketry.order.outbox.OrderRequests;
import com.basketry.order.outbox.OutboxEvent;
import com.basketry.order.support.FakeServices;
import com.basketry.order.support.WebTestBase;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * POST /orders/checkout with a coupon (DESIGN.md Section 2, order-service,
 * Coupons; ROADMAP A9), against the fake promotion-service: the code is
 * normalised before the fingerprint, priced after the cart rules and before
 * the price check, and a refusal or an unusable answer stores nothing.
 *
 * <p>The standard cart, sent with product 20 (merchant 4) first: merchant 3
 * 1 x 2.50, merchant 4 2 x 1.25. Coupon M3-HALF takes 1.25 off merchant 3
 * (total 3.75); FREE-ALL takes everything (total 0.00).
 */
class CouponCheckoutTests extends WebTestBase {

    private static final String PRICE_BODY = "{\"code\":\"M3-HALF\",\"merchants\":[{\"merchantId\":3,\"subtotal\":2.50},"
            + "{\"merchantId\":4,\"subtotal\":2.50}]}";

    private static String body(String coupon, String total) {
        return "{\"lines\":[{\"productId\":20,\"quantity\":2},{\"productId\":10,\"quantity\":1}],"
                + "\"couponCode\":" + (coupon == null ? "null" : "\"" + coupon + "\"")
                + ",\"cardNumber\":\"" + CARD + "\",\"expectedTotal\":" + total + "}";
    }

    private void givenCoupons() {
        givenTheStandardCart();
        services.givenCoupon("M3-HALF", Map.of(MERCHANT, "1.25"));
        services.givenCoupon("FREE-ALL", Map.of(MERCHANT, "2.50", OTHER_MERCHANT, "2.50"));
    }

    /**
     * The code as typed (" m3-half ") is normalised; promotion-service gets
     * exactly the normalised code and every merchant's subtotal in merchantId
     * order, with the internal key; the order keeps its discount. Mutation:
     * the merchants sent in reverse merchantId order.
     */
    @Test
    void aCouponIsPricedInMerchantIdOrderAndPlaced() throws Exception {
        givenCoupons();

        postCheckout(BUYER_JWT, "key-0001", body(" m3-half ", "3.75"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.couponCode").value("M3-HALF"))
                .andExpect(content().string(containsString("\"totalAmount\":3.75,")))
                .andExpect(content().string(containsString("{\"merchantId\":3,\"subtotal\":2.50,\"discount\":1.25,"
                        + "\"amount\":1.25,")));

        FakeServices.Call call = services.calls(FakeServices.PROMOTION).getFirst();
        assertThat(services.calls(FakeServices.PROMOTION)).hasSize(1);
        assertThat(call.body()).isEqualTo(PRICE_BODY);
        assertThat(call.apiKey()).isEqualTo(API_KEY);
        MerchantCharge leg = charges.findAll().stream().filter(charge -> charge.getMerchantId() == MERCHANT)
                .findFirst().orElseThrow();
        assertThat(leg.getDiscount()).isEqualByComparingTo("1.25");
        assertThat(leg.getCommission()).isEqualByComparingTo("0.06");
        assertThat(orders.findAll().getFirst().getCouponCode()).isEqualTo("M3-HALF");
    }

    /**
     * Without a coupon (absent or null) promotion-service is never called, so
     * its outage blocks nothing. Mutation: the validator calls
     * promotion-service with no code.
     */
    @Test
    void noCouponNeverCallsPromotionService() throws Exception {
        givenCoupons();
        services.answer(FakeServices.PROMOTION, 500, "{}");

        postCheckout(BUYER_JWT, "key-0001", standardBody(CARD)).andExpect(status().isAccepted());
        postCheckout(BUYER_JWT, "key-0002", body(null, "5.00")).andExpect(status().isAccepted());

        assertThat(services.calls(FakeServices.PROMOTION)).isEmpty();
    }

    /**
     * "m3-half" then "M3-HALF" with one key is a replay (200), not 409
     * IDEMPOTENCY_KEY_REUSED: the fingerprint sees the normalised code. The
     * replay prices nothing. Mutation: the code not upper-cased.
     */
    @Test
    void theSameCodeInAnotherCaseIsAReplay() throws Exception {
        givenCoupons();

        postCheckout(BUYER_JWT, "key-0001", body("m3-half", "3.75")).andExpect(status().isAccepted());
        postCheckout(BUYER_JWT, "key-0001", body("M3-HALF", "3.75")).andExpect(status().isOk());

        assertThat(services.calls(FakeServices.PROMOTION)).hasSize(1);
    }

    /**
     * A replay is answered before the internal key and before pricing, so it
     * needs no promotion-service. Mutation: the idempotency lookup moved after
     * the downstream calls.
     */
    @Test
    void aReplayNeedsNoPromotionService() throws Exception {
        givenCoupons();
        postCheckout(BUYER_JWT, "key-0001", body("M3-HALF", "3.75")).andExpect(status().isAccepted());
        services.answer(FakeServices.PROMOTION, 503, "{}");

        postCheckout(BUYER_JWT, "key-0001", body("M3-HALF", "3.75")).andExpect(status().isOk());
        assertThat(services.calls(FakeServices.PROMOTION)).hasSize(1);
    }

    /**
     * Each of promotion-service's four refusals is 409 COUPON_REFUSED with that
     * reason and a fixed detail that never quotes the code; nothing is stored.
     * Mutation: the reason left off the answer.
     */
    @ParameterizedTest
    @ValueSource(strings = {"COUPON_NOT_FOUND", "COUPON_INACTIVE", "COUPON_EXPIRED", "COUPON_NOT_APPLICABLE"})
    void eachRefusalIsCouponRefusedWithItsReason(String reason) throws Exception {
        givenCoupons();
        services.answer(FakeServices.PROMOTION, 409, "{\"status\":409,\"code\":\"" + reason + "\"}");

        postCheckout(BUYER_JWT, "key-0001", body("M3-HALF", "3.75"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUPON_REFUSED"))
                .andExpect(jsonPath("$.reason").value(reason))
                .andExpect(jsonPath("$.detail").value("The coupon cannot be used for this cart."))
                .andExpect(content().string(not(containsString("M3-HALF"))));
        assertThat(rowCounts()).containsExactly(0, 0, 0, 0);
    }

    /**
     * Every answer checkout cannot use is 503 PROMOTION_UNAVAILABLE, never a
     * guess, and stores nothing: 5xx, 401 (the keys differ), 400 (our bug), any
     * other status, a 409 with a reason not among the four, and an invalid 200
     * (a merchant missing, a discount above the subtotal, three decimal
     * places). The timeout and a refused connection are in
     * DownstreamTimeoutTests and DownstreamUnreachableTests. Mutation: the
     * client's DownstreamUnavailableException not mapped (a 500).
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "500|{}", "503|{}", "401|", "400|{}", "404|{}", "302|",
            "409|{\"status\":409,\"code\":\"COUPON_USED_UP\"}",
            "200|{\"merchants\":[{\"merchantId\":3,\"discount\":1.25}]}",
            "200|{\"merchants\":[{\"merchantId\":3,\"discount\":2.51},{\"merchantId\":4,\"discount\":0.00}]}",
            "200|{\"merchants\":[{\"merchantId\":3,\"discount\":1.255},{\"merchantId\":4,\"discount\":0.00}]}"})
    void anAnswerCheckoutCannotUseIsPromotionUnavailable(String answer) throws Exception {
        givenCoupons();
        int bar = answer.indexOf('|');
        services.answer(FakeServices.PROMOTION, Integer.parseInt(answer.substring(0, bar)), answer.substring(bar + 1));

        postCheckout(BUYER_JWT, "key-0001", body("M3-HALF", "3.75"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PROMOTION_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("M3-HALF"))));
        assertThat(rowCounts()).containsExactly(0, 0, 0, 0);
    }

    /**
     * CART_NOT_PURCHASABLE comes before the coupon (promotion-service is not
     * even called), and COUPON_REFUSED before PRICE_CHANGED. Mutation: the
     * price checked before the coupon is priced.
     */
    @Test
    void theRefusalsComeInTheirOrder() throws Exception {
        givenCoupons();

        postCheckout(BUYER_JWT, "key-0001", body("NO-SUCH-CODE", "1.00").replace("\"productId\":20", "\"productId\":99"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CART_NOT_PURCHASABLE"));
        assertThat(services.calls(FakeServices.PROMOTION)).isEmpty();

        postCheckout(BUYER_JWT, "key-0002", body("NO-SUCH-CODE", "1.00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUPON_REFUSED"))
                .andExpect(jsonPath("$.reason").value("COUPON_NOT_FOUND"));
    }

    /**
     * A coupon that changes the total: the buyer learns the discounted total
     * from PRICE_CHANGED (there is no quote endpoint), including when it sent
     * 0 for a cart that is not fully comped. Mutation: an expectedTotal of 0
     * not checked against the total.
     */
    @Test
    void theWrongTotalWithACouponIsPriceChangedWithTheDiscountedTotal() throws Exception {
        givenCoupons();

        postCheckout(BUYER_JWT, "key-0001", body("M3-HALF", "5.00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRICE_CHANGED"))
                .andExpect(content().string(containsString("\"total\":3.75")));
        postCheckout(BUYER_JWT, "key-0002", body("M3-HALF", "0"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRICE_CHANGED"))
                .andExpect(content().string(containsString("\"total\":3.75")));
        assertThat(rowCounts()).containsExactly(0, 0, 0, 0);
    }

    /**
     * A fully comped cart with expectedTotal 0 is placed: total 0.00, no
     * charge leg, one reserve per line, and the card number (still required)
     * in no outbox row. Mutation: expectedTotal 0 refused (as before A9).
     */
    @Test
    void aFullyCompedCartIsPlacedWithoutACharge() throws Exception {
        givenCoupons();

        postCheckout(BUYER_JWT, "key-0001", body("free-all", "0.00"))
                .andExpect(status().isAccepted())
                .andExpect(content().string(containsString("\"totalAmount\":0.00,")))
                .andExpect(content().string(containsString("{\"merchantId\":4,\"subtotal\":2.50,\"discount\":2.50,"
                        + "\"amount\":0.00,\"status\":null,\"reasonCode\":null}")));

        assertThat(charges.findAll()).isEmpty();
        assertThat(outboxRows()).extracting(OutboxEvent::getTopic).containsOnly(OrderRequests.RESERVE_TOPIC)
                .hasSize(2);
        assertThat(outboxRows()).extracting(OutboxEvent::getPayload).noneMatch(payload -> payload.contains(CARD));
    }
}
