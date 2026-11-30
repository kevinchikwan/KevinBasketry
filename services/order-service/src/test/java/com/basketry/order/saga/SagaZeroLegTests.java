package com.basketry.order.saga;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.order.order.LineStatus;
import com.basketry.order.order.OrderStatus;
import com.basketry.order.outbox.OrderRequests;
import com.basketry.order.outbox.OutboxEvent;
import com.basketry.order.outbox.OutboxStatus;
import com.basketry.order.support.SagaTestBase;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Orders with merchants that net zero (DESIGN.md Section 2, order-service,
 * Coupons): such a merchant has no charge leg but keeps its reservations, so
 * the coordinator never assumes every merchant has a leg, and an order whose
 * every merchant nets zero succeeds or fails on its reservations alone.
 * payment-service never sees a comped merchant: no charge request is written
 * for it, and a fully comped order writes the card number nowhere.
 *
 * <p>The orders: merchant 3 sells product 10 (1 x 2.50), merchant 4 product 20
 * (2 x 1.25), both at 5.00%. The discounts are given as promotion-service
 * would answer them (SagaTestBase.placedOrder).
 */
class SagaZeroLegTests extends SagaTestBase {

    private long fullyComped() {
        return placedOrder("FREE100", Map.of(MERCHANT, "2.50", OTHER_MERCHANT, "2.50"),
                priced(PRODUCT_A, MERCHANT, "2.50", 1), priced(PRODUCT_B, OTHER_MERCHANT, "1.25", 2));
    }

    private String succeededPayload(long id) {
        return rows(id, OrderRequests.SUCCEEDED_TOPIC).getFirst().getPayload();
    }

    /**
     * No charge leg, no charge request, the card number in no outbox row; the
     * last reservation decides SUCCEEDED, and order.succeeded lists both
     * merchants as comped, built from their lines. Mutations: the decision
     * waits for at least one CHARGED leg; a comped merchant left out of
     * order.succeeded; its commission null instead of 0.00.
     */
    @Test
    void aFullyCompedOrderSucceedsOnItsReservationsAlone() {
        long id = fullyComped();

        assertThat(charges.findByOrderIdOrderByMerchantIdAsc(id)).isEmpty();
        assertThat(orderOf(id).getTotalAmount()).isEqualByComparingTo("0.00");
        assertThat(rows(id, OrderRequests.CHARGE_TOPIC)).isEmpty();
        assertThat(rows(id, OrderRequests.RESERVE_TOPIC)).hasSize(2);
        assertThat(outboxRows()).extracting(OutboxEvent::getPayload).noneMatch(payload -> payload.contains(CARD));

        reserved(id, PRODUCT_A);
        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.PENDING);
        reserved(id, PRODUCT_B);

        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.SUCCEEDED);
        assertThat(succeededPayload(id))
                .contains("\"couponCode\":\"FREE100\",\"totalAmount\":0.00,")
                .contains("\"merchants\":["
                        + "{\"merchantId\":3,\"subtotal\":2.50,\"discount\":2.50,\"amount\":0.00,"
                        + "\"commissionRate\":null,\"commission\":0.00,\"transactionRef\":null},"
                        + "{\"merchantId\":4,\"subtotal\":2.50,\"discount\":2.50,\"amount\":0.00,"
                        + "\"commissionRate\":null,\"commission\":0.00,\"transactionRef\":null}]");
    }

    /**
     * Merchant 3 comped, merchant 4 charged: the reservations alone do not
     * decide, the one leg does; order.succeeded has both merchants in
     * merchantId order. Mutation: the decision ignores the charge legs.
     */
    @Test
    void aPartlyCompedOrderWaitsForItsOneChargeLeg() {
        long id = placedOrder("M3-FREE", Map.of(MERCHANT, "2.50"),
                priced(PRODUCT_A, MERCHANT, "2.50", 1), priced(PRODUCT_B, OTHER_MERCHANT, "1.25", 2));

        assertThat(charges.findByOrderIdOrderByMerchantIdAsc(id)).extracting(leg -> leg.getMerchantId())
                .containsExactly(OTHER_MERCHANT);
        assertThat(rows(id, OrderRequests.CHARGE_TOPIC)).hasSize(1);

        reserved(id, PRODUCT_A);
        reserved(id, PRODUCT_B);
        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.PENDING);
        charged(id, OTHER_MERCHANT);

        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.SUCCEEDED);
        assertThat(succeededPayload(id))
                .contains("\"totalAmount\":2.50,")
                .contains("\"merchants\":["
                        + "{\"merchantId\":3,\"subtotal\":2.50,\"discount\":2.50,\"amount\":0.00,"
                        + "\"commissionRate\":null,\"commission\":0.00,\"transactionRef\":null},"
                        + "{\"merchantId\":4,\"subtotal\":2.50,\"discount\":0.00,\"amount\":2.50,"
                        + "\"commissionRate\":5.00,\"commission\":0.13,\"transactionRef\":\"" + ref(OTHER_MERCHANT)
                        + "\"}]");
    }

    /**
     * A failed reservation fails a fully comped order: FAILING, the reserved
     * line released, no refund (nothing was charged); the release confirmed,
     * FAILED with the reservation's reason, and never order.succeeded.
     * Mutation: the reserved lines not released when the order has no charge
     * leg.
     */
    @Test
    void aFullyCompedOrderWhoseReservationFailsIsReleasedWithNoRefund() {
        long id = fullyComped();

        reserved(id, PRODUCT_A);
        reservationFailed(id, PRODUCT_B, "INSUFFICIENT_STOCK");

        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.FAILING);
        assertThat(lineOf(id, PRODUCT_A).getStatus()).isEqualTo(LineStatus.RELEASE_REQUESTED);
        assertThat(releases(id)).extracting(this::payloadOf).extracting(release -> release.get("productId"))
                .containsExactly(10);
        assertThat(refunds(id)).isEmpty();

        released(id, PRODUCT_A);

        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.FAILED);
        assertThat(rows(id, OrderRequests.FAILED_TOPIC)).singleElement().extracting(OutboxEvent::getPayload)
                .asString().contains("\"reasons\":[{\"leg\":\"RESERVE\",\"productId\":20,"
                        + "\"reasonCode\":\"INSUFFICIENT_STOCK\"}]");
        assertThat(rows(id, OrderRequests.SUCCEEDED_TOPIC)).isEmpty();
        assertThat(refunds(id)).isEmpty();
    }

    /**
     * No result by the deadline: both lines TIMED_OUT with their release due,
     * the unsent reserve requests cancelled, the order FAILING; there is no
     * charge to time out or refund. Mutation: the timer's past-deadline query
     * finds only orders with a charge leg still REQUESTED.
     */
    @Test
    void aFullyCompedOrderPastItsDeadlineTimesOutItsLines() {
        long id = fullyComped();

        assertThat(passAfter(DEADLINE)).isEqualTo(1);

        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.FAILING);
        assertThat(lineOf(id, PRODUCT_A).getStatus()).isEqualTo(LineStatus.TIMED_OUT);
        assertThat(lineOf(id, PRODUCT_B).getStatus()).isEqualTo(LineStatus.TIMED_OUT);
        assertThat(lineOf(id, PRODUCT_A).getCompensationDueAt()).isEqualTo(T0.plus(DEADLINE).plus(RESEND));
        assertThat(rows(id, OrderRequests.RESERVE_TOPIC)).extracting(OutboxEvent::getStatus)
                .containsOnly(OutboxStatus.CANCELLED);
        assertThat(charges.findByOrderIdOrderByMerchantIdAsc(id)).isEmpty();
        assertThat(refunds(id)).isEmpty();
        assertThat(rows(id, OrderRequests.SUCCEEDED_TOPIC)).isEmpty();
    }
}
