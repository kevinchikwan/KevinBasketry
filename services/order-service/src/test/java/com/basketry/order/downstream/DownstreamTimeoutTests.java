package com.basketry.order.downstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.basketry.order.support.FakeServices;
import com.basketry.order.support.OrderServiceTestBase;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * A slow service is a 503 once its read timeout passes, with no retry (DESIGN.md
 * Section 3, order-service). The timeout is shortened here so the test is quick.
 */
@TestPropertySource(properties = {
        "basketry.identity.read-timeout=300ms",
        "basketry.catalog.read-timeout=300ms",
        "basketry.merchant.read-timeout=300ms",
        "basketry.promotion.read-timeout=300ms"})
class DownstreamTimeoutTests extends OrderServiceTestBase {

    @Autowired
    private CatalogClient catalog;

    @Autowired
    private IdentityClient identity;

    @Autowired
    private MerchantClient merchantClient;

    @Autowired
    private PromotionClient promotion;

    /**
     * Each call gives up after its read timeout and is tried once. Mutations: the
     * read timeout not set on the request factory (the call waits for the 2 s
     * answer); a retry (two calls).
     */
    @Test
    void aSlowServiceIsUnavailableAfterTheReadTimeout() {
        services.answerAfter(FakeServices.PRODUCTS, Duration.ofSeconds(2));
        services.answerAfter(FakeServices.ACCOUNTS, Duration.ofSeconds(2));
        services.answerAfter(FakeServices.MERCHANTS, Duration.ofSeconds(2));
        services.answerAfter(FakeServices.PROMOTION, Duration.ofSeconds(2));

        Instant start = Instant.now();
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> catalog.products(List.of(10L))).code()).isEqualTo("CATALOG_UNAVAILABLE");
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> identity.account(12, "t")).code()).isEqualTo("IDENTITY_UNAVAILABLE");
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> merchantClient.merchants(List.of(3L))).code()).isEqualTo("MERCHANT_UNAVAILABLE");
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> promotion.discounts("SAVE10", new TreeMap<>(Map.of(3L, new BigDecimal("2.50"))))).code())
                .isEqualTo("PROMOTION_UNAVAILABLE");

        assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofMillis(1800));
        assertThat(services.calls()).hasSize(4);
    }

    /**
     * A checkout whose coupon pricing times out is 503 PROMOTION_UNAVAILABLE,
     * priced once, and stores nothing. Mutation: a retry of the pricing call
     * inside the checkout (two calls).
     */
    @Test
    void aCheckoutWhosePricingTimesOutIsUnavailableAndStoresNothing() {
        givenBuyer();
        givenProduct(10, MERCHANT, "2.50");
        givenMerchant(MERCHANT, "5.00");
        services.givenCoupon("SAVE-1", Map.of(MERCHANT, "1.00"));
        services.answerAfter(FakeServices.PROMOTION, Duration.ofSeconds(2));

        assertThat(catchThrowableOfType(com.basketry.order.checkout.CheckoutRefusedException.class,
                () -> checkout(new com.basketry.order.checkout.CheckoutCommand("key-0001",
                        List.of(new com.basketry.order.checkout.CheckoutCommand.CheckoutLine(10L, 1L)), "save-1", CARD,
                        new BigDecimal("1.50")))).code()).isEqualTo("PROMOTION_UNAVAILABLE");
        assertThat(services.calls(FakeServices.PROMOTION)).hasSize(1);
        assertThat(rowCounts()).containsExactly(0, 0, 0, 0);
    }
}
