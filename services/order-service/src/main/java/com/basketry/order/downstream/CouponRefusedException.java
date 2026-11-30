package com.basketry.order.downstream;

/**
 * promotion-service refused the coupon for this cart: its 409 with one of the
 * four refusal codes (DESIGN.md Section 2, promotion-service, Refusals).
 * Checkout answers 409 COUPON_REFUSED with {@link #reason()} and stores
 * nothing. The message never quotes the code.
 */
public class CouponRefusedException extends RuntimeException {

    /** promotion-service's refusals, in the order it checks them. */
    public enum Reason {
        COUPON_NOT_FOUND,
        COUPON_INACTIVE,
        COUPON_EXPIRED,
        COUPON_NOT_APPLICABLE
    }

    private final Reason reason;

    public CouponRefusedException(Reason reason) {
        super("Coupon refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
