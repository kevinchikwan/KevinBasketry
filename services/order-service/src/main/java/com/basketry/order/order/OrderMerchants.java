package com.basketry.order.order;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Every merchant of an order, in merchantId order, built only from the order's
 * stored rows (DESIGN.md Section 5, order.succeeded; ROADMAP A9), never from a
 * checkout's pricing in memory, so order.succeeded and the buyer's view
 * cannot disagree with each other or with the database:
 *
 * <ul>
 *   <li>a merchant with a charge leg: its subtotal, discount and amount as the
 *       leg holds them (ck_merchant_charge_amount: amount = subtotal -
 *       discount);</li>
 *   <li>a merchant without one (its net came to zero, fully comped): its
 *       subtotal is the sum of its lines, its amount 0.00, and its discount
 *       {@code subtotal - amount}, so the whole subtotal.</li>
 * </ul>
 */
public final class OrderMerchants {

    private static final BigDecimal NOTHING = new BigDecimal("0.00");

    private OrderMerchants() {
    }

    public static List<OrderMerchant> of(List<MerchantCharge> charges, List<OrderLine> lines) {
        Map<Long, BigDecimal> lineSubtotals = new TreeMap<>();
        for (OrderLine line : lines) {
            lineSubtotals.merge(line.getMerchantId(), line.getLineAmount(), BigDecimal::add);
        }
        Map<Long, MerchantCharge> legs = new TreeMap<>();
        for (MerchantCharge charge : charges) {
            legs.put(charge.getMerchantId(), charge);
        }
        TreeSet<Long> merchantIds = new TreeSet<>(lineSubtotals.keySet());
        merchantIds.addAll(legs.keySet());
        List<OrderMerchant> merchants = new ArrayList<>();
        for (long merchantId : merchantIds) {
            MerchantCharge leg = legs.get(merchantId);
            if (leg != null) {
                merchants.add(new OrderMerchant(merchantId, leg.getSubtotal(), leg.getDiscount(), leg.getAmount(),
                        leg));
            } else {
                BigDecimal subtotal = lineSubtotals.get(merchantId).setScale(2);
                merchants.add(new OrderMerchant(merchantId, subtotal, subtotal.subtract(NOTHING), NOTHING, null));
            }
        }
        return List.copyOf(merchants);
    }

    /**
     * @param charge the merchant's charge leg, or null when it had nothing to pay (comped)
     */
    public record OrderMerchant(long merchantId, BigDecimal subtotal, BigDecimal discount, BigDecimal amount,
                                MerchantCharge charge) {
    }
}
