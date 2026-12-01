package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.basketry.order.support.TestTokens;
import com.basketry.order.support.WebTestBase;
import org.junit.jupiter.api.Test;

/**
 * Every view of an order without a coupon, byte for byte, for a cart not in
 * merchantId order (product 20 of merchant 4 first, then product 10 of
 * merchant 3). The order reference is replaced by REF.
 *
 * <p>Pinned first on the code before A9's buyer view (7129e4e); A9 changed only
 * the buyer's merchants: subtotal and discount added to each, and the 202's
 * merchants in merchantId order, as the replay and the GET have them; then
 * (C4b, pinned on 1048a9d first) the 202's lines in productId order too. Each
 * test's mutation:
 *
 * <ul>
 *   <li>theNewOrder: the buyer's merchants in the cart's order (C4); the
 *       buyer's lines not sorted (C4b);</li>
 *   <li>theReplay: the replay's lines in reverse productId order;</li>
 *   <li>theBuyersRead: the buyer's discount without trailing zeros (0, not
 *       0.00, when there is none);</li>
 *   <li>theMerchantsRead: the merchant's commission shown as the amount;</li>
 *   <li>theAdminsRead: deadlineAt shown as createdAt.</li>
 * </ul>
 */
class OrderViewAnswerTests extends WebTestBase {

    private static final String BODY = "{\"lines\":[{\"productId\":20,\"quantity\":2},{\"productId\":10,\"quantity\":1}],"
            + "\"cardNumber\":\"" + CARD + "\",\"expectedTotal\":5.00}";

    private static final String HEAD = "{\"reference\":\"REF\",\"status\":\"PENDING\",\"totalAmount\":5.00,"
            + "\"couponCode\":null,\"createdAt\":\"2026-11-13T10:00:00Z\",";
    private static final String BUYER_MERCHANT_3 = "{\"merchantId\":3,\"subtotal\":2.50,\"discount\":0.00,"
            + "\"amount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null}";
    private static final String BUYER_MERCHANT_4 = "{\"merchantId\":4,\"subtotal\":2.50,\"discount\":0.00,"
            + "\"amount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null}";
    private static final String BUYER_LINE_10 = "{\"productId\":10,\"merchantId\":3,\"productName\":\"Product 10\","
            + "\"unitPrice\":2.50,\"quantity\":1,\"lineAmount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null}";
    private static final String BUYER_LINE_20 = "{\"productId\":20,\"merchantId\":4,\"productName\":\"Product 20\","
            + "\"unitPrice\":1.25,\"quantity\":2,\"lineAmount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null}";

    /** The 202: the merchants in merchantId order and the lines in productId order, as stored. */
    private static final String CREATED = HEAD
            + "\"merchants\":[" + BUYER_MERCHANT_3 + "," + BUYER_MERCHANT_4 + "],"
            + "\"lines\":[" + BUYER_LINE_10 + "," + BUYER_LINE_20 + "]}";

    /** The 200 replay and the buyer's GET: the stored rows, merchants by id, lines by productId. */
    private static final String STORED = HEAD
            + "\"merchants\":[" + BUYER_MERCHANT_3 + "," + BUYER_MERCHANT_4 + "],"
            + "\"lines\":[" + BUYER_LINE_10 + "," + BUYER_LINE_20 + "]}";

    private static final String MERCHANT_READ = "{\"reference\":\"REF\",\"status\":\"PENDING\",\"buyerAccountId\":12,"
            + "\"createdAt\":\"2026-11-13T10:00:00Z\",\"charge\":{\"subtotal\":2.50,\"discount\":0.00,\"amount\":2.50,"
            + "\"commissionRate\":5.00,\"commission\":0.13,\"status\":\"REQUESTED\",\"reasonCode\":null,"
            + "\"transactionRef\":null},\"lines\":[{\"productId\":10,\"productName\":\"Product 10\",\"unitPrice\":2.50,"
            + "\"quantity\":1,\"lineAmount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null}]}";

    private static final String ADMIN_READ = "{\"reference\":\"REF\",\"status\":\"PENDING\",\"needsAttention\":false,"
            + "\"buyerAccountId\":12,\"totalAmount\":5.00,\"couponCode\":null,\"createdAt\":\"2026-11-13T10:00:00Z\","
            + "\"deadlineAt\":\"2026-11-13T10:02:00Z\",\"decidedAt\":null,\"completedAt\":null,\"merchants\":["
            + "{\"merchantId\":3,\"subtotal\":2.50,\"discount\":0.00,\"amount\":2.50,\"commissionRate\":5.00,"
            + "\"commission\":0.13,\"status\":\"REQUESTED\",\"reasonCode\":null,\"transactionRef\":null,\"resends\":0,"
            + "\"compensationDueAt\":null},"
            + "{\"merchantId\":4,\"subtotal\":2.50,\"discount\":0.00,\"amount\":2.50,\"commissionRate\":5.00,"
            + "\"commission\":0.13,\"status\":\"REQUESTED\",\"reasonCode\":null,\"transactionRef\":null,\"resends\":0,"
            + "\"compensationDueAt\":null}],"
            + "\"lines\":["
            + "{\"productId\":10,\"merchantId\":3,\"productName\":\"Product 10\",\"unitPrice\":2.50,\"quantity\":1,"
            + "\"lineAmount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null,\"resends\":0,\"compensationDueAt\":null},"
            + "{\"productId\":20,\"merchantId\":4,\"productName\":\"Product 20\",\"unitPrice\":1.25,\"quantity\":2,"
            + "\"lineAmount\":2.50,\"status\":\"REQUESTED\",\"reasonCode\":null,\"resends\":0,\"compensationDueAt\":null}]}";

    private String post() throws Exception {
        return postCheckout(BUYER_JWT, "key-0001", BODY).andReturn().getResponse().getContentAsString();
    }

    private String read(String token) throws Exception {
        return mvc.perform(bearer(get("/orders/{reference}", reference()), token)).andReturn().getResponse()
                .getContentAsString();
    }

    private String reference() {
        return orders.findAll().getFirst().getOrderReference();
    }

    private String withoutReference(String body) {
        return body.replace(reference(), "REF");
    }

    @Test
    void theNewOrder() throws Exception {
        givenTheStandardCart();

        assertThat(withoutReference(post())).isEqualTo(CREATED);
    }

    @Test
    void theReplay() throws Exception {
        givenTheStandardCart();
        post();

        assertThat(withoutReference(post())).isEqualTo(STORED);
    }

    @Test
    void theBuyersRead() throws Exception {
        givenTheStandardCart();
        post();

        assertThat(withoutReference(read(BUYER_JWT))).isEqualTo(STORED);
    }

    @Test
    void theMerchantsRead() throws Exception {
        givenTheStandardCart();
        post();

        assertThat(withoutReference(read(TestTokens.merchant(30, MERCHANT)))).isEqualTo(MERCHANT_READ);
    }

    @Test
    void theAdminsRead() throws Exception {
        givenTheStandardCart();
        post();

        assertThat(withoutReference(read(TestTokens.admin()))).isEqualTo(ADMIN_READ);
    }
}
