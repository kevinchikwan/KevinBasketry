package com.basketry.order.checkout;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * order-service's copy of promotion-service's coupon code rule
 * (CouponCode.normalise; DESIGN.md Section 2, promotion-service, Codes): strip
 * (Unicode whitespace, {@link String#strip()}, not {@link String#trim()}),
 * refuse any character outside ASCII letters, digits, {@code _} and {@code -},
 * upper-case with {@link Locale#ROOT}, then 4 to 32 characters. Checking before
 * upper-casing refuses the characters that upper-case into ASCII ({@code ſ} to
 * S, {@code ß} to SS, {@code ﬁ} to FI, {@code ı} to I).
 *
 * <p>The rule is copied, not shared: both services test their copy against
 * docs/coupon-code-vectors.txt (CouponCodeRuleVectorTests here), so the copies
 * cannot drift apart unseen. The normalised code is what the fingerprint,
 * promotion-service, the order and order.succeeded see; V3's
 * ck_customer_order_coupon_code holds the same rule in the database.
 */
final class CouponCodeRule {

    static final int MIN_LENGTH = 4;
    static final int MAX_LENGTH = 32;

    private static final Pattern INPUT_CHARACTERS = Pattern.compile("[A-Za-z0-9_-]*");

    private CouponCodeRule() {
    }

    /**
     * @param raw the code as typed
     * @return the normalised code, or empty when the rule refuses it
     */
    static Optional<String> normalise(String raw) {
        String stripped = raw == null ? "" : raw.strip();
        if (!INPUT_CHARACTERS.matcher(stripped).matches()
                || stripped.length() < MIN_LENGTH || stripped.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        return Optional.of(stripped.toUpperCase(Locale.ROOT));
    }
}
