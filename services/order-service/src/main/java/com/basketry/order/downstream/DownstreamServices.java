package com.basketry.order.downstream;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The four services checkout calls synchronously (DESIGN.md Section 2,
 * order-service, checkout step 5): {@code basketry.identity},
 * {@code basketry.catalog}, {@code basketry.merchant} and {@code basketry.promotion} (only for a coupon)
 * in application.yml.
 */
@ConfigurationProperties("basketry")
public record DownstreamServices(Endpoint identity, Endpoint catalog, Endpoint merchant, Endpoint promotion) {

    /**
     * @param baseUrl        from BASKETRY_IDENTITY_URL, BASKETRY_CATALOG_URL, BASKETRY_MERCHANT_URL or
     *                       BASKETRY_PROMOTION_URL
     * @param connectTimeout to open a connection (2 s)
     * @param readTimeout    to wait for the answer (5 s); there is no retry inside a checkout
     */
    public record Endpoint(String baseUrl, Duration connectTimeout, Duration readTimeout) {
    }
}
