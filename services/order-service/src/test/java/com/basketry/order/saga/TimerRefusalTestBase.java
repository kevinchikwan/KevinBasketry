package com.basketry.order.saga;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.order.order.OrderStatus;
import com.basketry.order.support.SagaTestBase;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * The database refuses the saga timer's update of an order with a coupon: a
 * CHECK added for the test only refuses a FAILING order. PostgreSQL's error
 * text then quotes the order's row, coupon code included (DESIGN.md Section 3,
 * order-service). The order stays PENDING; with the CHECK gone, the next pass
 * handles it. The subclasses differ only in their log levels, each in its own
 * context (basketry.test.context), so each output capture is its own.
 */
abstract class TimerRefusalTestBase extends SagaTestBase {

    static final String SENTINEL = "REFUSEDCODE-7Q2Z";

    private static final String CONSTRAINT = "ck_test_refused";

    /** One refused pass, then one that is not. @return the order's id */
    long refusedTimerUpdate() {
        long id = placedOrder(SENTINEL, Map.of(MERCHANT, "1.25"), priced(PRODUCT_A, MERCHANT, "2.50", 1));
        jdbc.execute("ALTER TABLE customer_order ADD CONSTRAINT " + CONSTRAINT + " CHECK (status <> 'FAILING')");
        try {
            assertThat(passAfter(DEADLINE)).isEqualTo(1);
            assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.PENDING);
        } finally {
            jdbc.execute("ALTER TABLE customer_order DROP CONSTRAINT " + CONSTRAINT);
        }
        assertThat(passAfter(Duration.ZERO)).isEqualTo(1);
        assertThat(orderOf(id).getStatus()).isNotEqualTo(OrderStatus.PENDING);
        assertThat(orderOf(id).getCouponCode()).isEqualTo(SENTINEL);
        return id;
    }

    /** The timer's whole line, to its end: the order's id and the exception's class. */
    static void assertLoggedByClassOnly(String output, long orderId) {
        assertThat(output.lines().filter(line -> line.contains("The timer could not handle order")).toList())
                .singleElement().asString().endsWith("The timer could not handle order " + orderId
                        + ": org.springframework.dao.DataIntegrityViolationException");
    }

    static void assertNoLineHoldsTheCode(String output) {
        assertThat(output.lines().filter(line -> line.toUpperCase(Locale.ROOT).contains(SENTINEL)).toList())
                .as("log lines that hold the coupon code").isEmpty();
    }
}
