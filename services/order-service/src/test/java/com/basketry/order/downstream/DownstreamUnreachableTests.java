package com.basketry.order.downstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A service nobody listens for is a 503 with its own code, not an exception
 * escaping as a 500, and its log line names the failure's class only, never a
 * message, which holds the URL (F0). Mutations: RestClientException not caught in
 * HttpAnswer; not caught in PromotionClient; HttpAnswer logs the exception's
 * message.
 */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class DownstreamUnreachableTests {

    @DynamicPropertySource
    static void nobodyListens(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + closedPort();
        registry.add("basketry.identity.base-url", () -> url);
        registry.add("basketry.catalog.base-url", () -> url);
        registry.add("basketry.merchant.base-url", () -> url);
        registry.add("basketry.promotion.base-url", () -> url);
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    private IdentityClient identity;

    @Autowired
    private CatalogClient catalog;

    @Autowired
    private MerchantClient merchantClient;

    @Autowired
    private PromotionClient promotion;

    @Test
    void eachRefusedConnectionIsItsServicesCode(CapturedOutput output) {
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> identity.account(12, "t")).code()).isEqualTo("IDENTITY_UNAVAILABLE");
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> catalog.products(List.of(10L))).code()).isEqualTo("CATALOG_UNAVAILABLE");
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> merchantClient.merchants(List.of(3L))).code()).isEqualTo("MERCHANT_UNAVAILABLE");
        assertThat(catchThrowableOfType(DownstreamUnavailableException.class,
                () -> promotion.discounts("SAVE10", new TreeMap<>(Map.of(3L, new BigDecimal("2.50"))))).code())
                .isEqualTo("PROMOTION_UNAVAILABLE");
        assertThat(output.getAll().lines().filter(line -> line.contains("-service did not answer: ")))
                .hasSize(4)
                .allSatisfy(line -> assertThat(line).matches(".*-service did not answer: [\\w.$]+Exception"));
    }
}
