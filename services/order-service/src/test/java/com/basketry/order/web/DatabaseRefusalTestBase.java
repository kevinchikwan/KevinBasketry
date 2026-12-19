package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.order.outbox.OrderRequests;
import com.basketry.order.outbox.OutboxEvent;
import com.basketry.order.outbox.OutboxStatus;
import com.basketry.order.support.WebTestBase;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;

/**
 * The database refuses a checkout's row for a reason the service does not
 * expect, so not the lost race for an Idempotency-Key (DESIGN.md Section 3,
 * order-service, Unexpected errors): a CHECK added for the test only refuses a
 * PENDING charge request holding {@link #CARD_SENTINEL}, or an order with the
 * coupon code {@link #COUPON_SENTINEL}. A bare 500 and nothing stored; with
 * the CHECK gone, the same request is accepted, so the CHECK was the reason.
 *
 * <p>The two differ in what can leak them. PostgreSQL's error text ("Failing
 * row contains (...)") cuts each column at 64 bytes: it holds the whole coupon
 * code, but the charge request's payload only up to its eventId, never the
 * card number. So the card number can leak only through a logger that prints
 * the bound payload, and the coupon code also through every line that quotes
 * the error text.
 *
 * <p>The CHECKs write each sentinel in two parts, so no statement of the test
 * itself holds one. The subclasses differ only in their log levels, each in
 * its own context (basketry.test.context), so each output capture is its own.
 */
abstract class DatabaseRefusalTestBase extends WebTestBase {

    /** Approved by payment-service's mock, as in PendingCardNumberLoggingTests. */
    static final String CARD_SENTINEL = "4929117300568841";
    static final String COUPON_SENTINEL = "REFUSEDCODE-7Q2Z";

    /** What OrderExceptionHandler logs for each refusal: the exception's class, nothing else. */
    static final String UNEXPECTED =
            "Unexpected error: org.springframework.dao.DataIntegrityViolationException";

    private static final String CONSTRAINT = "ck_test_refused";

    /** A checkout whose charge request's outbox row is refused: the answer's body. */
    String refusedForTheCardNumber() throws Exception {
        givenTheStandardCart();
        String answer = refused("outbox_event", "NOT (topic = '" + OrderRequests.CHARGE_TOPIC
                + "' AND status = 'PENDING' AND payload LIKE '%' || '49291173' || '00568841' || '%')",
                standardBody(CARD_SENTINEL));
        List<OutboxEvent> chargeRequests = outboxRows().stream()
                .filter(row -> row.getTopic().equals(OrderRequests.CHARGE_TOPIC)).toList();
        assertThat(chargeRequests).hasSize(2).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(OutboxStatus.PENDING);
            assertThat(row.getPayload()).contains(CARD_SENTINEL);
        });
        return answer;
    }

    /** A checkout whose order's row is refused for its coupon code: the answer's body. */
    String refusedForTheCouponCode() throws Exception {
        givenTheStandardCart();
        services.givenCoupon(COUPON_SENTINEL, Map.of(MERCHANT, "1.25"));
        String answer = refused("customer_order", "coupon_code NOT LIKE '%' || 'REFUSED' || 'CODE' || '%'",
                "{\"lines\":[{\"productId\":10,\"quantity\":1},{\"productId\":20,\"quantity\":2}],\"couponCode\":\""
                        + COUPON_SENTINEL + "\",\"cardNumber\":\"" + CARD + "\",\"expectedTotal\":3.75}");
        assertThat(orders.findAll()).singleElement()
                .satisfies(order -> assertThat(order.getCouponCode()).isEqualTo(COUPON_SENTINEL));
        return answer;
    }

    private String refused(String table, String check, String body) throws Exception {
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT " + CONSTRAINT + " CHECK (" + check + ")");
        String answer;
        try {
            answer = postCheckout(BUYER_JWT, "key-0001", body).andExpect(status().isInternalServerError())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch(
                    "{\"title\":\"Internal Server Error\",\"status\":500,\"instance\":\"/orders/checkout\"}", answer);
            assertThat(rowCounts()).containsOnly(0);
        } finally {
            jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT " + CONSTRAINT);
        }
        postCheckout(BUYER_JWT, "key-0001", body).andExpect(status().isAccepted());
        return answer;
    }

    /** No line holds {@code sentinel}, in any case. */
    static void assertNoLineHolds(String output, String sentinel) {
        assertThat(output.lines().filter(line -> line.toUpperCase(Locale.ROOT).contains(sentinel)).toList())
                .as("log lines that hold " + sentinel).isEmpty();
    }
}
