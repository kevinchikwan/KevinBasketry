package com.basketry.order.checkout;

import com.basketry.order.checkout.CheckoutRefusedException.CouponRefused;
import com.basketry.order.checkout.CheckoutRefusedException.Unavailable;
import com.basketry.order.downstream.CouponRefusedException;
import com.basketry.order.downstream.DownstreamUnavailableException;
import com.basketry.order.downstream.PromotionClient;
import com.basketry.order.order.Amounts;
import com.basketry.order.order.Amounts.PricedLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * The coupon's discounts from promotion-service (DESIGN.md Section 2,
 * order-service, Coupons). Without a code it calls nothing, so a checkout
 * without a coupon never depends on promotion-service. With one it sends every
 * merchant's subtotal in merchantId order, once, with no retry: a refusal is
 * 409 COUPON_REFUSED, anything else that is not a valid answer 503
 * PROMOTION_UNAVAILABLE. CheckoutService calls it after the cart rules and
 * before the price check, with no transaction open.
 */
@Component
class PromotionCoupons implements CouponValidator {

    private final PromotionClient promotion;

    PromotionCoupons(PromotionClient promotion) {
        this.promotion = promotion;
    }

    @Override
    public Map<Long, BigDecimal> discounts(String couponCode, List<PricedLine> lines) {
        if (couponCode == null) {
            return Map.of();
        }
        try {
            return promotion.discounts(couponCode, Amounts.subtotals(lines));
        } catch (CouponRefusedException refused) {
            throw new CouponRefused(refused.reason());
        } catch (DownstreamUnavailableException unavailable) {
            throw new Unavailable(unavailable.code(), unavailable.getMessage());
        }
    }
}
