package com.basketry.conversation.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The two services conversation-service calls: identity-service for its JWKS
 * (verifying bearer tokens) and order-service for a buyer's first message
 * ({@code basketry.identity} and {@code basketry.order} in application.yml).
 */
@ConfigurationProperties("basketry")
public record DownstreamServices(Endpoint identity, Endpoint order) {

    /**
     * @param baseUrl        from BASKETRY_IDENTITY_URL or BASKETRY_ORDER_URL
     * @param connectTimeout to open a connection (2 s)
     * @param readTimeout    to wait for the answer (5 s); there is no retry
     */
    public record Endpoint(String baseUrl, Duration connectTimeout, Duration readTimeout) {
    }
}
