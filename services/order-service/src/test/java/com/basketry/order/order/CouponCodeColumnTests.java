package com.basketry.order.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.basketry.order.support.OrderServiceTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * V3's ck_customer_order_coupon_code holds what the code rule guarantees, with
 * promotion-service's ck_coupon_code expression: a stored code is always
 * normalised, so order.succeeded never carries one that promotion-service's
 * parser refuses (it would go to the dead-letter topic and the coupon would
 * not be counted). Plain SQL, past the application, on H2 here and on
 * PostgreSQL in postgresTest. Each refusal names the constraint, so a row
 * refused for another reason cannot pass for it.
 */
class CouponCodeColumnTests extends OrderServiceTestBase {

    private static final String INSERT = "INSERT INTO customer_order (id, order_reference, buyer_account_id,"
            + " idempotency_key, request_fingerprint, status, needs_attention, coupon_code, total_amount,"
            + " deadline_at, created_at) VALUES (nextval('customer_order_id_seq'), ?, 12, ?, 'f', 'PENDING', FALSE, ?,"
            + " 1.00, TIMESTAMP WITH TIME ZONE '2027-01-01 00:00:00+00', TIMESTAMP WITH TIME ZONE '2027-01-01 00:00:00+00')";

    private int next;

    /**
     * No coupon, and every edge the rule accepts. A null passes a CHECK on both
     * databases, so the expression needs no {@code IS NULL} branch. Mutations:
     * {@code CHAR_LENGTH(coupon_code) BETWEEN 5 AND 32}; {@code BETWEEN 4 AND 31}.
     */
    @Test
    void noCodeAndEveryNormalisedEdgeAreStored() {
        for (String code : new String[] {null, "ABCD", "ABCDEFGHIJKLMNOPQRSTUVWXYZ012345", "____", "----", "SAVE-10_X"}) {
            insert(code);
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customer_order", Integer.class)).isEqualTo(6);
    }

    /**
     * Mutations: the NOT REGEXP_LIKE dropped (lower case, space, É and newline
     * pass); the anchored {@code REGEXP_LIKE(coupon_code, '^[A-Z0-9_-]{4,32}$')}
     * (the newline passes on H2 only); {@code BETWEEN 1 AND 32} (ABC passes);
     * {@code BETWEEN 4 AND 33} (33 characters pass; the column holds 50).
     */
    @Test
    void aCodeIsStoredOnlyNormalised() {
        for (String code : new String[] {"save10", "SAVE 10", "SAV\u00C9", "SAVE10\n", "ABC",
                "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456"}) {
            assertThatThrownBy(() -> insert(code))
                    .as(code)
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("ck_customer_order_coupon_code");
        }
    }

    private void insert(String code) {
        next++;
        // No CHECK on the reference's form: only its uniqueness and length matter here.
        jdbc.update(INSERT, "ORD-" + String.format("%020d", next), "key-column-" + next, code);
    }
}
