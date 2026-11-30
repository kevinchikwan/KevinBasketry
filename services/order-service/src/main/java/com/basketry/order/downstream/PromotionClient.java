package com.basketry.order.downstream;

import com.basketry.order.config.InternalApiKey;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * promotion-service's POST /internal/coupons/price, the coupon of a checkout
 * (DESIGN.md Section 2, order-service, Coupons; the contract is
 * docs/contracts/coupon-pricing.json), with the internal key.
 *
 * <ul>
 *   <li>The request: the normalised code and every merchant's subtotal, in
 *       ascending merchantId order (a {@link SortedMap}), each a JSON number
 *       at scale 2.</li>
 *   <li>200: exactly the merchants sent, in the order sent, each with a
 *       discount that is a JSON number, 0 or more, with at most 2 decimal
 *       places and at most that merchant's subtotal; unknown fields are
 *       ignored. The body is read strictly: UTF-8 only, no repeated field,
 *       nothing after the object, numbers as BigDecimal.</li>
 *   <li>409 with one of the four refusal codes: {@link CouponRefusedException}.</li>
 *   <li>Anything else (a timeout, a connection failure, 5xx, 401, any other
 *       status, an answer above {@value #MAX_ANSWER_BYTES} bytes or one that
 *       breaks a rule above): {@link DownstreamUnavailableException} with
 *       PROMOTION_UNAVAILABLE, logged (an ERROR unless it is an outage), never
 *       guessed. No retry: pricing writes nothing, and the buyer's client
 *       retries the checkout with the same key.</li>
 * </ul>
 *
 * <p>Neither the code nor a body is ever logged: each log line names only the
 * rule that was broken.
 */
@Component
public class PromotionClient {

    static final String SERVICE = "promotion-service";
    static final String PATH = "/internal/coupons/price";
    /** promotion-service's own limit on the merchants of one request. */
    public static final int MAX_MERCHANTS = 100;
    /** 100 merchants answer in about 5 KB. */
    static final int MAX_ANSWER_BYTES = 64 * 1024;
    private static final String CODE = DownstreamUnavailableException.PROMOTION;
    private static final int MAX_DISCOUNT_SCALE = 2;

    private static final Logger log = LoggerFactory.getLogger(PromotionClient.class);

    private final RestClient restClient;
    private final InternalApiKey apiKey;
    private final JsonMapper json;
    private final ObjectReader strictReader;

    public PromotionClient(RestClient promotionRestClient, InternalApiKey apiKey, JsonMapper json) {
        this.restClient = promotionRestClient;
        this.apiKey = apiKey;
        this.json = json;
        // FAIL_ON_TRAILING_TOKENS is Jackson 3's default; it is named so the rule does not rest on a default.
        this.strictReader = json.reader()
                .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /**
     * @param code      a normalised coupon code
     * @param subtotals every merchant of the cart and its subtotal (above 0, scale 2), in merchantId order
     * @return each merchant's discount at scale 2, in merchantId order
     * @throws CouponRefusedException         promotion-service refused the coupon for this cart
     * @throws DownstreamUnavailableException PROMOTION_UNAVAILABLE: no answer checkout can use
     */
    public Map<Long, BigDecimal> discounts(String code, SortedMap<Long, BigDecimal> subtotals) {
        if (code == null || subtotals.isEmpty() || subtotals.size() > MAX_MERCHANTS) {
            throw new IllegalArgumentException("A code and 1 to " + MAX_MERCHANTS + " merchants are needed");
        }
        Answer answer = post(body(code, subtotals));
        if (answer.tooLarge()) {
            throw HttpAnswer.unreadable(CODE, SERVICE, "its answer is larger than " + MAX_ANSWER_BYTES + " bytes");
        }
        return switch (answer.status()) {
            case 200 -> discountsOf(readObject(answer.body()), subtotals);
            case 409 -> throw refusal(readObject(answer.body()));
            default -> throw new HttpAnswer(answer.status(), "").unexpected(CODE, SERVICE,
                    "the services' BASKETRY_INTERNAL_API_KEY values must match");
        };
    }

    private byte[] body(String code, SortedMap<Long, BigDecimal> subtotals) {
        ObjectNode body = json.createObjectNode();
        body.put("code", code);
        ArrayNode merchants = body.putArray("merchants");
        subtotals.forEach((merchantId, subtotal) -> merchants.addObject()
                .put("merchantId", merchantId)
                .put("subtotal", subtotal.setScale(2)));
        return json.writeValueAsBytes(body);
    }

    private Answer post(byte[] body) {
        try {
            return restClient.post()
                    .uri(PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> apiKey.value().ifPresent(key -> headers.set(InternalApiKey.HEADER, key)))
                    .body(body)
                    .exchange((sent, response) -> {
                        byte[] bytes = response.getBody().readNBytes(MAX_ANSWER_BYTES + 1);
                        return new Answer(response.getStatusCode().value(), bytes, bytes.length > MAX_ANSWER_BYTES);
                    });
        } catch (RestClientException unreachable) {
            log.warn("{} did not answer: {}", SERVICE, unreachable.getClass().getSimpleName());
            throw new DownstreamUnavailableException(CODE, SERVICE + " did not answer", unreachable);
        }
    }

    /** Strict UTF-8, one JSON object, no repeated field, nothing after it. */
    private JsonNode readObject(byte[] bytes) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException notUtf8) {
            throw HttpAnswer.unreadable(CODE, SERVICE, "its answer is not valid UTF-8");
        }
        JsonNode tree;
        try {
            tree = strictReader.readTree(text);
        } catch (JacksonException unreadable) {
            // Only the kind of failure: Jackson's message can quote the input.
            throw HttpAnswer.unreadable(CODE, SERVICE, "its answer is not strict JSON");
        }
        if (tree == null || !tree.isObject()) {
            throw HttpAnswer.unreadable(CODE, SERVICE, "its answer is not a JSON object");
        }
        return tree;
    }

    private static Map<Long, BigDecimal> discountsOf(JsonNode answer, SortedMap<Long, BigDecimal> subtotals) {
        JsonNode merchants = answer.get("merchants");
        if (merchants == null || !merchants.isArray()) {
            throw HttpAnswer.unreadable(CODE, SERVICE, "it has no merchants array");
        }
        if (merchants.size() != subtotals.size()) {
            throw HttpAnswer.unreadable(CODE, SERVICE, "it does not answer exactly the merchants sent");
        }
        List<Long> sent = List.copyOf(subtotals.keySet());
        Map<Long, BigDecimal> discounts = new LinkedHashMap<>();
        for (int i = 0; i < sent.size(); i++) {
            JsonNode merchant = merchants.get(i);
            if (!merchant.isObject()) {
                throw HttpAnswer.unreadable(CODE, SERVICE, "a merchant is not an object");
            }
            long merchantId = HttpAnswer.required(merchant, "merchantId",
                    node -> node.isIntegralNumber() && node.canConvertToLong(), JsonNode::longValue, CODE, SERVICE);
            if (merchantId != sent.get(i)) {
                throw HttpAnswer.unreadable(CODE, SERVICE, "it does not answer the merchants in the order sent");
            }
            BigDecimal discount = HttpAnswer.required(merchant, "discount", JsonNode::isNumber,
                    JsonNode::decimalValue, CODE, SERVICE);
            if (discount.signum() < 0 || discount.stripTrailingZeros().scale() > MAX_DISCOUNT_SCALE) {
                throw HttpAnswer.unreadable(CODE, SERVICE,
                        "a discount is negative or has more than " + MAX_DISCOUNT_SCALE + " decimal places");
            }
            if (discount.compareTo(subtotals.get(merchantId)) > 0) {
                throw HttpAnswer.unreadable(CODE, SERVICE, "a discount is above its merchant's subtotal");
            }
            discounts.put(merchantId, discount.setScale(MAX_DISCOUNT_SCALE));
        }
        return discounts;
    }

    private static RuntimeException refusal(JsonNode problem) {
        JsonNode code = problem.get("code");
        if (code != null && code.isString()) {
            for (CouponRefusedException.Reason reason : CouponRefusedException.Reason.values()) {
                if (reason.name().equals(code.stringValue())) {
                    return new CouponRefusedException(reason);
                }
            }
        }
        return HttpAnswer.unreadable(CODE, SERVICE, "its 409 has no known refusal code");
    }

    private record Answer(int status, byte[] body, boolean tooLarge) {
    }
}
