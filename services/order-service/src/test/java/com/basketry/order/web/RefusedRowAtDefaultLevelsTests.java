package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a checkout's row and this class
 * turns no logger up: the production case (DatabaseRefusalTestBase). Its own
 * context (basketry.test.context).
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "basketry.test.context=refused-row-default-levels")
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    /**
     * The one that detects the database's error text, which quotes the coupon
     * code. Mutations: application.yml's org.hibernate.orm.jdbc.error line
     * removed (Hibernate logs the row at WARN); the catch-all handler removed
     * (the exception leaves MockMvc unanswered); the handler logs the
     * exception instead of its class.
     */
    @Test
    void theRefusedCouponCodeIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        assertThat(refusedForTheCouponCode()).doesNotContainIgnoringCase(COUPON_SENTINEL);

        // The canary: the handler's line, so the capture is not empty.
        assertThat(output.getAll()).contains(UNEXPECTED);
        assertNoLineHolds(output.getAll(), COUPON_SENTINEL);
    }

    /**
     * Detects the catch-all handler removed (no answer). It cannot detect the
     * other two mutations above: PostgreSQL cuts the payload before the card
     * number, so the error text never holds it.
     */
    @Test
    void theRefusedCardNumberIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        assertThat(refusedForTheCardNumber()).doesNotContain(CARD_SENTINEL);

        assertThat(output.getAll()).contains(UNEXPECTED);
        assertNoLineHolds(output.getAll(), CARD_SENTINEL);
    }
}
