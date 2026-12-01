package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.order.order.MerchantCharge;
import com.basketry.order.support.FakeServices;
import com.basketry.order.support.PostgresContextCustomizerFactory;
import com.basketry.order.support.PromotionServiceInJvm;
import com.basketry.order.support.TestTokens;
import com.basketry.order.support.WebTestBase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Checkout against the real promotion-service (ROADMAP A9), not the fake: its
 * own application, started in this JVM on a random port
 * ({@link PromotionServiceInJvm}), on H2, or in postgresTest on a "promotion"
 * database of the shared PostgreSQL container with its "postgres" profile.
 * Coupons are created through its Admin API, as Admin would. Only
 * identity-service (its JWKS, for the Admin token), catalog-service and
 * merchant-service are still the fake.
 *
 * <p>The cart: product 10 of merchant 3, 1 x 25.50, and product 20 of
 * merchant 4, 2 x 1.25 (2.50); 28.00 without a coupon. Each test uses codes of
 * its own, since promotion-service's data stays for the whole class.
 * promotion-service is stopped by the last test.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Import(RealPromotionServiceCheckoutTests.RealPromotionService.class)
class RealPromotionServiceCheckoutTests extends WebTestBase {

    private static final long ABSENT_MERCHANT = 5;
    private static PromotionServiceInJvm promotion;
    /** Set once the last test stops it: it is never started twice. */
    private static boolean stopped;

    private final HttpClient client = HttpClient.newHttpClient();

    /**
     * The real service's URL in place of the fake's. A registrar bean, not a
     * second @DynamicPropertySource: with two of those on one name the base
     * class's value won. Started once, when this class's context binds it.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class RealPromotionService {

        @Bean
        DynamicPropertyRegistrar realPromotionServiceUrl() {
            return registry -> registry.add("basketry.promotion.base-url", () -> promotion().baseUrl());
        }
    }

    private static synchronized PromotionServiceInJvm promotion() {
        if (stopped) {
            throw new IllegalStateException("promotion-service was stopped by the last test");
        }
        if (promotion == null) {
            Map<String, String> properties = new LinkedHashMap<>();
            properties.put("server.port", "0");
            properties.put("spring.main.banner-mode", "off");
            properties.put("basketry.internal.api-key", API_KEY);
            properties.put("basketry.identity.base-url", FakeServices.shared().baseUrl());
            properties.put("basketry.coupon-usage.consumer.enabled", "false");
            if (PostgresContextCustomizerFactory.onPostgres()) {
                PostgreSQLContainer postgres = PostgresContextCustomizerFactory.container();
                createPromotionDatabase(postgres);
                properties.put("spring.profiles.active", "postgres");
                properties.put("spring.datasource.url", postgres.getJdbcUrl().replaceFirst("/orders(\\?|$)", "/promotion$1"));
                properties.put("spring.datasource.username", postgres.getUsername());
                properties.put("spring.datasource.password", postgres.getPassword());
            }
            promotion = PromotionServiceInJvm.start(properties);
        }
        return promotion;
    }

    private static void createPromotionDatabase(PostgreSQLContainer postgres) {
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword());
             Statement statement = connection.createStatement()) {
            try (ResultSet exists = statement.executeQuery("SELECT 1 FROM pg_database WHERE datname = 'promotion'")) {
                if (exists.next()) {
                    return;
                }
            }
            statement.execute("CREATE DATABASE promotion");
        } catch (Exception failed) {
            throw new IllegalStateException("Could not create the promotion database", failed);
        }
    }

    @AfterAll
    static void stopPromotionService() throws Exception {
        if (promotion != null) {
            promotion.close();
            promotion = null;
            stopped = true;
        }
    }

    private void givenTheCart() {
        givenBuyer();
        givenProduct(PRODUCT_A, MERCHANT, "25.50");
        givenProduct(PRODUCT_B, OTHER_MERCHANT, "1.25");
        givenMerchant(MERCHANT, "5.00");
        givenMerchant(OTHER_MERCHANT, "5.00");
    }

    private static String body(String coupon, String total) {
        return "{\"lines\":[{\"productId\":20,\"quantity\":2},{\"productId\":10,\"quantity\":1}],"
                + "\"couponCode\":\"" + coupon + "\",\"cardNumber\":\"" + CARD + "\",\"expectedTotal\":" + total + "}";
    }

    /** POST /coupons as Admin; returns the new coupon's id. */
    private long createCoupon(String code, String scope, Long merchantId, String type, String value,
                              Instant expiresAt) throws Exception {
        String request = "{\"code\":\"" + code + "\",\"scope\":\"" + scope + "\","
                + (merchantId == null ? "" : "\"merchantId\":" + merchantId + ",")
                + "\"discountType\":\"" + type + "\",\"discountValue\":" + value
                + ",\"expiresAt\":\"" + expiresAt + "\"}";
        HttpResponse<String> created = client.send(HttpRequest.newBuilder(URI.create(promotion().baseUrl() + "/coupons"))
                .header("Authorization", "Bearer " + TestTokens.admin())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        Matcher id = Pattern.compile("\"id\":(\\d+)").matcher(created.body());
        assertThat(id.find()).isTrue();
        return Long.parseLong(id.group(1));
    }

    private long createCoupon(String code, String scope, Long merchantId, String type, String value)
            throws Exception {
        return createCoupon(code, scope, merchantId, type, value, Instant.now().plus(30, ChronoUnit.DAYS)
                .truncatedTo(ChronoUnit.SECONDS));
    }

    private void deactivate(long id) throws Exception {
        HttpResponse<String> answer = client.send(HttpRequest.newBuilder(
                        URI.create(promotion().baseUrl() + "/coupons/" + id + "/deactivate"))
                .header("Authorization", "Bearer " + TestTokens.admin())
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
    }

    private MerchantCharge leg(long merchantId) {
        return charges.findAll().stream().filter(charge -> charge.getMerchantId() == merchantId).findFirst()
                .orElseThrow();
    }

    /**
     * A merchant coupon: 10% of merchant 3's 25.50 is 2.55; merchant 4 pays
     * in full. The fake promotion-service is never called. Mutation: the
     * merchant ids sent one off (promotion-service then finds merchant 3 not
     * in the cart: COUPON_NOT_APPLICABLE).
     */
    @Test
    @Order(1)
    void aMerchantCouponIsPricedByPromotionService() throws Exception {
        givenTheCart();
        createCoupon("REAL-M3-TEN", "MERCHANT", MERCHANT, "PERCENTAGE", "10");

        postCheckout(BUYER_JWT, "key-0001", body("real-m3-ten", "25.45"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.totalAmount").value(25.45))
                .andExpect(jsonPath("$.couponCode").value("REAL-M3-TEN"))
                .andExpect(jsonPath("$.merchants[0].discount").value(2.55))
                .andExpect(jsonPath("$.merchants[0].amount").value(22.95))
                .andExpect(jsonPath("$.merchants[1].discount").value(0.00))
                .andExpect(jsonPath("$.merchants[1].amount").value(2.50));

        assertThat(leg(MERCHANT).getDiscount()).isEqualByComparingTo("2.55");
        assertThat(leg(OTHER_MERCHANT).getDiscount()).isEqualByComparingTo("0.00");
        assertThat(services.calls(FakeServices.PROMOTION)).isEmpty();
    }

    /**
     * A platform coupon of 5.00 over 25.50 and 2.50 is split in proportion,
     * in whole pennies: 4.55 and 0.45. Mutation: only the lowest merchantId
     * sent to promotion-service (merchant 3 then gets the whole 5.00).
     */
    @Test
    @Order(2)
    void aPlatformCouponIsSplitOverTwoMerchants() throws Exception {
        givenTheCart();
        createCoupon("REAL-FIVE-OFF", "PLATFORM", null, "FIXED", "5.00");

        postCheckout(BUYER_JWT, "key-0001", body("REAL-FIVE-OFF", "23.00"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.totalAmount").value(23.00))
                .andExpect(jsonPath("$.merchants[0].discount").value(4.55))
                .andExpect(jsonPath("$.merchants[1].discount").value(0.45));

        assertThat(leg(MERCHANT).getAmount()).isEqualByComparingTo("20.95");
        assertThat(leg(OTHER_MERCHANT).getAmount()).isEqualByComparingTo("2.05");
    }

    /**
     * A platform coupon larger than the cart comps it (capped at 28.00): the
     * total is 0.00, no merchant has a charge leg, and the order is placed.
     * Mutation: a comped merchant still given a charge leg.
     */
    @Test
    @Order(3)
    void aFullyCompedOrderIsPlacedWithoutACharge() throws Exception {
        givenTheCart();
        createCoupon("REAL-ALL-FREE", "PLATFORM", null, "FIXED", "100.00");

        postCheckout(BUYER_JWT, "key-0001", body("REAL-ALL-FREE", "0"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.totalAmount").value(0.00))
                .andExpect(jsonPath("$.merchants[0].discount").value(25.50))
                .andExpect(jsonPath("$.merchants[0].amount").value(0.00))
                .andExpect(jsonPath("$.merchants[0].status").doesNotExist())
                .andExpect(jsonPath("$.merchants[1].discount").value(2.50))
                .andExpect(jsonPath("$.merchants[1].amount").value(0.00));

        assertThat(charges.findAll()).isEmpty();
        assertThat(orders.findAll()).hasSize(1);
    }

    /**
     * Each of the four refusals, as promotion-service decides them, is 409
     * COUPON_REFUSED with its reason, and nothing is stored: an unknown code, a
     * deactivated coupon, an expired one (it expires two seconds after it is
     * created: a bounded wait), and a merchant coupon of a merchant not in the
     * cart. Mutation: CouponRefused mapped to PROMOTION_UNAVAILABLE.
     */
    @Test
    @Order(4)
    void promotionServicesFourRefusalsAreCouponRefused() throws Exception {
        givenTheCart();
        deactivate(createCoupon("REAL-GONE", "PLATFORM", null, "PERCENTAGE", "10"));
        Instant expiry = Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.MILLIS);
        createCoupon("REAL-SOON-OVER", "PLATFORM", null, "PERCENTAGE", "10", expiry);
        createCoupon("REAL-M5-ONLY", "MERCHANT", ABSENT_MERCHANT, "PERCENTAGE", "10");
        long wait = Duration.between(Instant.now(), expiry).toMillis() + 200;
        assertThat(wait).as("wait for the expiry (time limit 5 s)").isLessThan(5_000);
        if (wait > 0) {
            Thread.sleep(wait);
        }

        Map<String, String> refusals = new LinkedHashMap<>();
        refusals.put("REAL-NO-SUCH", "COUPON_NOT_FOUND");
        refusals.put("REAL-GONE", "COUPON_INACTIVE");
        refusals.put("REAL-SOON-OVER", "COUPON_EXPIRED");
        refusals.put("REAL-M5-ONLY", "COUPON_NOT_APPLICABLE");
        int key = 1;
        for (Map.Entry<String, String> refusal : refusals.entrySet()) {
            postCheckout(BUYER_JWT, "key-000" + key++, body(refusal.getKey(), "28.00"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("COUPON_REFUSED"))
                    .andExpect(jsonPath("$.reason").value(refusal.getValue()));
        }
        assertThat(rowCounts()).containsExactly(0, 0, 0, 0);
    }

    /**
     * promotion-service stopped: a checkout with a coupon is 503
     * PROMOTION_UNAVAILABLE and stores nothing, while one without a coupon is
     * still placed. Runs last: it stops the service. Mutation: the client's
     * refused connection not mapped (a 500).
     */
    @Test
    @Order(5)
    void promotionServiceDownIsPromotionUnavailable() throws Exception {
        givenTheCart();
        createCoupon("REAL-LAST", "PLATFORM", null, "PERCENTAGE", "10");
        stopPromotionService();

        postCheckout(BUYER_JWT, "key-0001", body("REAL-LAST", "25.20"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PROMOTION_UNAVAILABLE"));
        assertThat(rowCounts()).containsExactly(0, 0, 0, 0);

        postCheckout(BUYER_JWT, "key-0002", "{\"lines\":[{\"productId\":10,\"quantity\":1}],\"cardNumber\":\""
                + CARD + "\",\"expectedTotal\":25.50}").andExpect(status().isAccepted());
        assertThat(rowCounts().getFirst()).isEqualTo(1);
    }
}
