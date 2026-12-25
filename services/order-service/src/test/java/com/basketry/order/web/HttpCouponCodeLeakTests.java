package com.basketry.order.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.order.support.FakeServices;
import com.basketry.order.support.LogLevelsRestored;
import com.basketry.order.support.TestTokens;
import com.basketry.order.support.WebTestBase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/**
 * A coupon code is a shared secret (DESIGN.md Section 2, promotion-service):
 * over HTTP it is in no log line, while Spring's web layer, the HTTP client
 * (RestClient and Spring's HTTP support) and our own packages log at TRACE and
 * Tomcat at DEBUG, through a checkout, its replay and the GET, each of the four
 * refusals, a code the rule refuses, and every way promotion-service can be
 * unavailable (statuses, an invalid or oversized answer, a timeout). The only
 * answers that show it are its own order's buyer and Admin views (couponCode,
 * the normalised code). A refused connection is not sent here (the shared
 * fake cannot refuse one): PromotionClient's line for it names only the
 * exception's class, and the request is the same as here.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.http=TRACE",
        "logging.level.org.springframework.web.client=TRACE",
        "logging.level.org.apache.tomcat=DEBUG",
        "logging.level.org.apache.coyote=DEBUG",
        "logging.level.org.apache.catalina=DEBUG",
        "logging.level.com.basketry=TRACE",
        "basketry.promotion.read-timeout=300ms"})
class HttpCouponCodeLeakTests extends WebTestBase {

    /** Every logger the properties above set: put back for the classes after this one. */
    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.springframework.web",
            "org.springframework.http", "org.springframework.web.client", "org.apache.tomcat", "org.apache.coyote",
            "org.apache.catalina", "com.basketry");

    /** Typed in lower case with spaces; normalised to LEAKCHECK-7Q2Z. Either form must never be logged. */
    private static final String TYPED = " leakcheck-7q2z ";
    private static final String SENTINEL = "leakcheck";

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> post(String key, String coupon, String total) throws Exception {
        String body = "{\"lines\":[{\"productId\":10,\"quantity\":1},{\"productId\":20,\"quantity\":2}],"
                + "\"couponCode\":\"" + coupon + "\",\"cardNumber\":\"" + CARD + "\",\"expectedTotal\":" + total + "}";
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/orders/checkout"))
                .header("Authorization", "Bearer " + BUYER_JWT)
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String token, String location) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + location))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static boolean holdsTheCode(String text) {
        return text.toLowerCase(Locale.ROOT).contains(SENTINEL);
    }

    /**
     * Mutation: BuyerOrder's toString unmasked. Spring's TRACE line "Writing
     * [BuyerOrder[...]]" then holds the code; this test found that leak (A9).
     */
    @Test
    void theCouponCodeIsInNoLogLineAndOnlyInItsOrdersViews(CapturedOutput output) throws Exception {
        givenTheStandardCart();
        services.givenCoupon("LEAKCHECK-7Q2Z", Map.of(MERCHANT, "1.25"));
        List<HttpResponse<String>> refusals = new ArrayList<>();

        // A checkout, its replay, the buyer's and Admin's GET: the views of its own order.
        HttpResponse<String> created = post("key-0001", TYPED, "3.75");
        HttpResponse<String> replayed = post("key-0001", TYPED, "3.75");
        String location = created.headers().firstValue("Location").orElseThrow();
        HttpResponse<String> read = get(BUYER_JWT, location);
        HttpResponse<String> adminRead = get(TestTokens.admin(), location);
        // A code the rule refuses, then PRICE_CHANGED with the code.
        refusals.add(post("key-0002", "leakcheck.7q2z", "3.75"));
        refusals.add(post("key-0003", TYPED, "5.00"));
        // Each of the four refusals.
        int key = 10;
        for (String reason : List.of("COUPON_NOT_FOUND", "COUPON_INACTIVE", "COUPON_EXPIRED", "COUPON_NOT_APPLICABLE")) {
            services.answer(FakeServices.PROMOTION, 409, "{\"status\":409,\"code\":\"" + reason + "\"}");
            refusals.add(post("key-00" + key++, TYPED, "3.75"));
        }
        // Each way promotion-service is unavailable.
        for (String answer : List.of("500|{}", "401|", "400|{}", "404|{}", "409|{\"code\":\"OTHER\"}",
                "200|{\"merchants\":[]}", "200|{\"merchants\":[{\"merchantId\":3,\"discount\":9.99},"
                        + "{\"merchantId\":4,\"discount\":0.00}]}")) {
            int bar = answer.indexOf('|');
            services.answer(FakeServices.PROMOTION, Integer.parseInt(answer.substring(0, bar)),
                    answer.substring(bar + 1));
            refusals.add(post("key-00" + key++, TYPED, "3.75"));
        }
        services.answerBytes(FakeServices.PROMOTION, 200, new byte[70_000]);
        refusals.add(post("key-00" + key++, TYPED, "3.75"));
        services.reset();
        givenTheStandardCart();
        services.givenCoupon("LEAKCHECK-7Q2Z", Map.of(MERCHANT, "1.25"));
        services.answerAfter(FakeServices.PROMOTION, Duration.ofSeconds(1));
        refusals.add(post("key-00" + key, TYPED, "3.75"));

        assertThat(List.of(created.statusCode(), replayed.statusCode(), read.statusCode(), adminRead.statusCode()))
                .containsExactly(202, 200, 200, 200);
        assertThat(refusals).extracting(HttpResponse::statusCode)
                .containsExactly(400, 409, 409, 409, 409, 409, 503, 503, 503, 503, 503, 503, 503, 503, 503);
        // The check would be empty if the logging were off.
        assertThat(output).contains("Completed 202 ACCEPTED").contains("Completed 409 CONFLICT")
                .contains("Completed 503 SERVICE_UNAVAILABLE").contains("o.s.web.client.DefaultRestClient")
                .contains("promotion-service did not answer").contains("larger than 65536 bytes");
        assertThat(holdsTheCode(output.getAll())).as("a log line holds the code").isFalse();
        assertThat(refusals).allSatisfy(response -> assertThat(holdsTheCode(response.body())).isFalse());
        for (HttpResponse<String> view : List.of(created, replayed, read, adminRead)) {
            assertThat(view.body()).contains("\"couponCode\":\"LEAKCHECK-7Q2Z\",");
            assertThat(view.body().toLowerCase(Locale.ROOT).split(SENTINEL, -1)).hasSize(2);
        }
    }
}
