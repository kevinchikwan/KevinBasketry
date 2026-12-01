package com.basketry.order.checkout;

import com.basketry.order.order.Amounts.PricedLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Each merchant's discount for a coupon (DESIGN.md Section 2, order-service,
 * Coupons): {@link PromotionCoupons}, promotion-service's pricing.
 */
public interface CouponValidator {

    /**
     * @param couponCode null for no coupon
     * @param lines      the priced lines of the cart
     * @return each merchant's discount; a merchant not in the map has none
     * @throws CheckoutRefusedException.CouponRefused 409 COUPON_REFUSED
     * @throws CheckoutRefusedException.Unavailable   503 PROMOTION_UNAVAILABLE
     */
    Map<Long, BigDecimal> discounts(String couponCode, List<PricedLine> lines);
}
