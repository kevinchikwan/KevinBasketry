package com.basketry.order.downstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.basketry.order.support.FakeServices;
import com.basketry.order.support.OrderServiceTestBase;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * PromotionClient over real HTTP (DESIGN.md Section 2, order-service,
 * Coupons): what it sends, what it reads, and that anything but a valid answer
 * or one of the four refusals is PROMOTION_UNAVAILABLE, never a guess. The
 * exchange itself is pinned by PromotionContractTests.
 */
@ExtendWith(OutputCaptureExtension.class)
class PromotionClientTests extends OrderServiceTestBase {

    /** Never in a log line, whatever happens to the call. */
    private static final String CODE = "SENTINEL-CODE-77";
    private static final String PROMOTION_UNAVAILABLE = "PROMOTION_UNAVAILABLE";

    @Autowired
    private PromotionClient promotion;

    /** Merchant 3 at 25.50, merchant 5 at 10.00. */
    private static SortedMap<Long, BigDecimal> cart() {
        SortedMap<Long, BigDecimal> cart = new TreeMap<>();
        cart.put(5L, new BigDecimal("10.00"));
        cart.put(3L, new BigDecimal("25.50"));
        return cart;
    }

    private String unavailableCode() {
        return catchThrowableOfType(DownstreamUnavailableException.class,
                () -> promotion.discounts(CODE, cart())).code();
    }

    private void answer(int status, String body) {
        services.answer(FakeServices.PROMOTION, status, body);
    }

    /**
     * Each discount at scale 2, keyed and ordered by merchantId; a discount
     * equal to the subtotal (a comped merchant) and 0 are valid. Mutations: the
     * discount kept at the scale sent; the subtotal check {@code >= 0} (a
     * discount equal to the subtotal refused).
     */
    @Test
    void eachMerchantsDiscountIsAnsweredAtScale2() {
        answer(200, "{\"merchants\":[{\"merchantId\":3,\"discount\":25.5},{\"merchantId\":5,\"discount\":0}]}");

        Map<Long, BigDecimal> discounts = promotion.discounts(CODE, cart());

        assertThat(discounts).containsExactly(Map.entry(3L, new BigDecimal("25.50")),
                Map.entry(5L, new BigDecimal("0.00")));
    }

    /**
     * The merchants go in merchantId order, whatever order the map was filled
     * in, each subtotal at scale 2, with the key and JSON. Mutations: the key
     * header not sent (the fake answers 401); the subtotal written at the scale
     * given ({@code 10.0}).
     */
    @Test
    void theRequestCarriesTheKeyAndTheMerchantsInIdOrder() {
        services.givenCoupon(CODE, Map.of());
        SortedMap<Long, BigDecimal> cart = new TreeMap<>(Map.of(5L, new BigDecimal("10.0"), 3L,
                new BigDecimal("25.50")));

        promotion.discounts(CODE, cart);

        FakeServices.Call call = services.calls(FakeServices.PROMOTION).getFirst();
        assertThat(call.apiKey()).isEqualTo(API_KEY);
        assertThat(call.contentType()).startsWith("application/json");
        assertThat(call.body()).isEqualTo("{\"code\":\"" + CODE
                + "\",\"merchants\":[{\"merchantId\":3,\"subtotal\":25.50},{\"merchantId\":5,\"subtotal\":10.00}]}");
    }

    /**
     * A 200 promotion-service would never give is PROMOTION_UNAVAILABLE and an
     * ERROR that names only the rule. Mutations: the order check left out (the
     * reordered answer used); the size check left out (a missing or an extra
     * merchant); the negative check left out; the subtotal check left out; the
     * decimal-places check left out; a string discount accepted
     * ({@code isNumber} replaced by {@code isValueNode}); STRICT_DUPLICATE_DETECTION
     * left out; FAIL_ON_TRAILING_TOKENS left out; USE_BIG_DECIMAL_FOR_FLOATS left out
     * (2.550000000000000001 read as the double 2.55); the code written into a log line.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"merchants\":[{\"merchantId\":5,\"discount\":1.00},{\"merchantId\":3,\"discount\":2.55}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},{\"merchantId\":5,\"discount\":1.00},"
                    + "{\"merchantId\":7,\"discount\":0.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},{\"merchantId\":3,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},{\"merchantId\":6,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":-0.01},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":25.51},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.555},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.550000000000000001},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":\"2.55\"},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":null},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":\"3\",\"discount\":2.55},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},5]}",
            "{\"discounts\":[]}",
            "{\"merchants\":{}}",
            "[]",
            "not json",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},{\"merchantId\":5,\"discount\":1.00}],"
                    + "\"merchants\":[{\"merchantId\":3,\"discount\":0.00},{\"merchantId\":5,\"discount\":0.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55,\"discount\":0.00},{\"merchantId\":5,\"discount\":1.00}]}",
            "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},{\"merchantId\":5,\"discount\":1.00}]} {}"})
    void anAnswerPromotionNeverGivesIsUnavailable(String body, CapturedOutput output) {
        answer(200, body);

        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("ERROR").contains("promotion-service gave an answer order-service cannot read")
                .doesNotContain(CODE);
    }

    /**
     * Unknown fields are ignored, at the top and in a merchant: a field
     * promotion-service adds later must not stop every coupon checkout.
     * Mutation: a merchant with more than its two fields refused.
     */
    @Test
    void unknownFieldsInTheAnswerAreIgnored() {
        answer(200, "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55,\"note\":\"x\"},"
                + "{\"merchantId\":5,\"discount\":1.00}],\"pricedAt\":\"2026-11-30T10:00:00Z\"}");

        assertThat(promotion.discounts(CODE, cart())).containsEntry(3L, new BigDecimal("2.55"));
    }

    /** Bytes that are not UTF-8 are refused, never repaired. Mutation: the strict decoder replaced by new String. */
    @Test
    void anAnswerThatIsNotUtf8IsUnavailable(CapturedOutput output) {
        byte[] head = "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55,\"note\":\"".getBytes(StandardCharsets.US_ASCII);
        byte[] tail = "\"},{\"merchantId\":5,\"discount\":1.00}]}".getBytes(StandardCharsets.US_ASCII);
        byte[] body = new byte[head.length + 1 + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        // A lead byte with no continuation byte after it.
        body[head.length] = (byte) 0xC3;
        System.arraycopy(tail, 0, body, head.length + 1, tail.length);
        services.answerBytes(FakeServices.PROMOTION, 200, body);

        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("its answer is not valid UTF-8");
    }

    /**
     * 64 KB exactly is read; one byte more is refused before it is parsed.
     * Mutations: the limit 64 * 1024 - 1 (the 65,536-byte answer refused);
     * the length compared with {@code >} MAX + 1 (the 65,537-byte answer read).
     */
    @Test
    void anAnswerAbove64KbIsUnavailable(CapturedOutput output) {
        String valid = "{\"merchants\":[{\"merchantId\":3,\"discount\":2.55},{\"merchantId\":5,\"discount\":1.00}]";
        answer(200, valid + " ".repeat(64 * 1024 - valid.length() - 1) + "}");
        assertThat(promotion.discounts(CODE, cart())).hasSize(2);

        answer(200, valid + " ".repeat(64 * 1024 - valid.length()) + "}");
        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("ERROR").contains("its answer is larger than 65536 bytes");
    }

    /**
     * Each of the four refusals is a CouponRefusedException with that reason.
     * Mutation: every 409 taken as COUPON_NOT_FOUND.
     */
    @ParameterizedTest
    @ValueSource(strings = {"COUPON_NOT_FOUND", "COUPON_INACTIVE", "COUPON_EXPIRED", "COUPON_NOT_APPLICABLE"})
    void aRefusalCarriesItsReason(String reason) {
        answer(409, "{\"title\":\"Conflict\",\"status\":409,\"detail\":\"Coupon refused: " + reason
                + "\",\"instance\":\"/internal/coupons/price\",\"code\":\"" + reason + "\"}");

        assertThat(catchThrowableOfType(CouponRefusedException.class, () -> promotion.discounts(CODE, cart()))
                .reason().name()).isEqualTo(reason);
    }

    /**
     * A 409 without one of the four codes is never passed on as a reason.
     * Mutation: an unknown code mapped to COUPON_NOT_FOUND.
     */
    @ParameterizedTest
    @ValueSource(strings = {"{\"status\":409,\"code\":\"COUPON_USED_UP\"}", "{\"status\":409}",
            "{\"status\":409,\"code\":7}", "not json"})
    void a409WithoutAKnownRefusalIsUnavailable(String body, CapturedOutput output) {
        answer(409, body);

        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("ERROR").doesNotContain(CODE);
    }

    /**
     * A 401 means the keys differ (an ERROR naming the variable); a 400 or a 404
     * means a bug (an ERROR); a 5xx is an outage (a WARN). None quotes the code.
     * Mutation: the 401 hint left out.
     */
    @Test
    void statusesOtherThan200And409(CapturedOutput output) {
        answer(401, "");
        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("ERROR").contains("BASKETRY_INTERNAL_API_KEY values must match");

        answer(400, "{\"status\":400}");
        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("promotion-service answered 400, which it never sends for a valid call");

        answer(404, "{}");
        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("promotion-service answered 404, which it never sends for a valid call");

        answer(503, "{}");
        assertThat(unavailableCode()).isEqualTo(PROMOTION_UNAVAILABLE);
        assertThat(output).contains("WARN").contains("promotion-service answered 503").doesNotContain(CODE);
    }
}
