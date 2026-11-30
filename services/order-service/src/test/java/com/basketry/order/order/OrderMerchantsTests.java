package com.basketry.order.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.order.order.Amounts.PricedLine;
import com.basketry.order.order.OrderMerchants.OrderMerchant;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Every merchant of an order, built only from its stored rows (ROADMAP A9):
 * a merchant with a charge leg as the leg holds it, a merchant without one
 * (fully comped) from its lines, with {@code discount = subtotal - amount}
 * and an amount of 0.00. order.succeeded and the buyer's view both use it,
 * so they cannot disagree.
 */
class OrderMerchantsTests {

    private static final Map<Long, BigDecimal> RATES = Map.of(3L, new BigDecimal("5.00"),
            4L, new BigDecimal("5.00"), 5L, new BigDecimal("5.00"));

    private static PricedLine line(long productId, long merchantId, String price, int quantity) {
        return new PricedLine(productId, merchantId, "Product " + productId, new BigDecimal(price), quantity);
    }

    /** The rows a checkout with these lines and discounts would store. */
    private static List<OrderMerchant> stored(List<PricedLine> cart, Map<Long, BigDecimal> discounts) {
        Amounts amounts = Amounts.of(cart, RATES, discounts);
        List<MerchantCharge> charges = amounts.charges().stream().map(leg -> new MerchantCharge(7, leg)).toList();
        List<OrderLine> lines = amounts.lines().stream().map(line -> new OrderLine(7, line)).toList();
        return OrderMerchants.of(charges, lines);
    }

    /**
     * Merchant 5 comped across two lines, merchant 3 charged with a discount,
     * merchant 4 charged without one; in merchantId order whatever the cart's
     * order. Mutations: a comped merchant left out; its subtotal from its first
     * line only; its discount 0.00; the merchants in cart order.
     */
    @Test
    void chargedMerchantsComeFromTheirLegAndCompedOnesFromTheirLines() {
        List<OrderMerchant> merchants = stored(
                List.of(line(50, 5, "0.40", 1), line(40, 4, "1.25", 2), line(30, 3, "8.50", 3), line(51, 5, "0.30", 2)),
                Map.of(3L, new BigDecimal("19.99"), 5L, new BigDecimal("1.00")));

        assertThat(merchants).extracting(OrderMerchant::merchantId).containsExactly(3L, 4L, 5L);
        assertThat(merchants.get(0)).satisfies(m -> {
            assertThat(m.subtotal()).isEqualTo(new BigDecimal("25.50"));
            assertThat(m.discount()).isEqualTo(new BigDecimal("19.99"));
            assertThat(m.amount()).isEqualTo(new BigDecimal("5.51"));
            assertThat(m.charge()).isNotNull();
        });
        assertThat(merchants.get(1)).satisfies(m -> {
            assertThat(m.discount()).isEqualTo(new BigDecimal("0.00"));
            assertThat(m.amount()).isEqualTo(new BigDecimal("2.50"));
        });
        assertThat(merchants.get(2)).satisfies(m -> {
            assertThat(m.subtotal()).isEqualTo(new BigDecimal("1.00"));
            assertThat(m.discount()).isEqualTo(new BigDecimal("1.00"));
            assertThat(m.amount()).isEqualTo(new BigDecimal("0.00"));
            assertThat(m.charge()).isNull();
        });
    }

    /** Every merchant comped: each from its lines, amounts 0.00. Mutation: an empty list when there is no leg. */
    @Test
    void aFullyCompedOrderListsEveryMerchant() {
        List<OrderMerchant> merchants = stored(List.of(line(30, 3, "2.50", 1), line(40, 4, "1.25", 2)),
                Map.of(3L, new BigDecimal("2.50"), 4L, new BigDecimal("2.50")));

        assertThat(merchants).extracting(OrderMerchant::merchantId).containsExactly(3L, 4L);
        assertThat(merchants).allSatisfy(m -> {
            assertThat(m.charge()).isNull();
            assertThat(m.amount()).isEqualTo(new BigDecimal("0.00"));
            assertThat(m.discount()).isEqualTo(m.subtotal());
        });
    }
}
