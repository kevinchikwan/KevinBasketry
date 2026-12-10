package com.basketry.conversation.order;

import com.basketry.conversation.order.OrderLookupException.OrderNotFound;
import com.basketry.conversation.order.OrderLookupException.OrderUnavailable;
import com.basketry.conversation.order.OrderLookupException.TokenRefused;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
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

/**
 * order-service's GET /orders/{reference}?view=buyer, only when a buyer's first
 * message opens a thread (DESIGN.md Section 3, conversation-service,
 * order-service client): with the caller's Authorization header as it came,
 * connect 2 s, read 5 s, no retry, outside any database transaction.
 *
 * <ul>
 *   <li>200: the order is the caller's; its {@code merchants} are read. The
 *       body is read strictly (UTF-8 only, no repeated field, nothing after
 *       the object, at most {@value #MAX_ANSWER_BYTES} bytes); it must be
 *       the order asked for, with at least one merchant, each merchantId a
 *       whole number above 0. Other fields are ignored.</li>
 *   <li>404: {@link OrderNotFound}. 401: {@link TokenRefused}.</li>
 *   <li>503, a timeout or a refused connection: {@link OrderUnavailable}
 *       with a WARN (an outage). Any other status (a redirect included: it is
 *       never followed) or an answer that breaks a rule above:
 *       {@link OrderUnavailable} with an ERROR (a bug or a mismatch), never
 *       guessed.</li>
 * </ul>
 *
 * <p>Neither the token nor order-service's answer is ever logged: each line
 * names only the status or the rule that was broken, and a failure to connect
 * only the exception's classes.
 */
@Component
public class OrderClient {

    static final String SERVICE = "order-service";
    /** order-service's form of a reference; checked before it goes into the URL. */
    static final Pattern REFERENCE = Pattern.compile("ORD-[A-Z2-7]{20}");
    /** The largest buyer view (100 lines with 100-character names, 100 merchants) is about 65 KB. */
    static final int MAX_ANSWER_BYTES = 256 * 1024;

    private static final Logger log = LoggerFactory.getLogger(OrderClient.class);

    private final RestClient restClient;
    private final ObjectReader strictReader;

    public OrderClient(RestClient orderRestClient, JsonMapper json) {
        this.restClient = orderRestClient;
        // FAIL_ON_TRAILING_TOKENS is Jackson 3's default; it is named so the rule does not rest on a default.
        this.strictReader = json.reader()
                .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /**
     * @param reference     an order reference of order-service's form
     * @param authorization the caller's Authorization header, as it came
     * @return the order's merchants, when the order is the caller's
     * @throws OrderNotFound    the order does not exist or is not the caller's
     * @throws TokenRefused     order-service refused the token
     * @throws OrderUnavailable no answer a thread can be opened with
     */
    public Set<Long> merchantsOf(String reference, String authorization) {
        if (reference == null || !REFERENCE.matcher(reference).matches()) {
            throw new IllegalArgumentException("Not an order reference");
        }
        if (authorization == null || authorization.isEmpty()) {
            throw new IllegalArgumentException("No Authorization header to forward");
        }
        Answer answer = get(reference, authorization);
        if (answer.tooLarge()) {
            throw unreadable("its answer is larger than " + MAX_ANSWER_BYTES + " bytes");
        }
        return switch (answer.status()) {
            case 200 -> merchants(readObject(answer.body()), reference);
            case 404 -> throw new OrderNotFound();
            case 401 -> throw new TokenRefused();
            case 503 -> {
                log.warn("{} answered 503", SERVICE);
                throw new OrderUnavailable();
            }
            default -> {
                log.error("{} answered {}, which it never sends for a valid call", SERVICE, answer.status());
                throw new OrderUnavailable();
            }
        };
    }

    private Answer get(String reference, String authorization) {
        try {
            return restClient.get()
                    .uri(uri -> uri.path("/orders/{reference}").queryParam("view", "buyer").build(reference))
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((sent, response) -> {
                        byte[] bytes = response.getBody().readNBytes(MAX_ANSWER_BYTES + 1);
                        return new Answer(response.getStatusCode().value(), bytes, bytes.length > MAX_ANSWER_BYTES);
                    });
        } catch (RestClientException unreachable) {
            log.warn("{} did not answer: {}", SERVICE, classes(unreachable));
            throw new OrderUnavailable();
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
            throw unreadable("its answer is not valid UTF-8");
        }
        JsonNode tree;
        try {
            tree = strictReader.readTree(text);
        } catch (JacksonException notJson) {
            // Only the kind of failure: Jackson's message can quote the input.
            throw unreadable("its answer is not strict JSON");
        }
        if (tree == null || !tree.isObject()) {
            throw unreadable("its answer is not a JSON object");
        }
        return tree;
    }

    private static Set<Long> merchants(JsonNode order, String reference) {
        JsonNode answered = order.get("reference");
        if (answered == null || !answered.isString() || !reference.equals(answered.stringValue())) {
            throw unreadable("its answer is not the order asked for");
        }
        JsonNode merchants = order.get("merchants");
        if (merchants == null || !merchants.isArray() || merchants.isEmpty()) {
            throw unreadable("its answer has no merchants");
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (JsonNode merchant : merchants) {
            JsonNode id = merchant.isObject() ? merchant.get("merchantId") : null;
            if (id == null || !id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) {
                throw unreadable("a merchantId is missing or not a whole number above 0");
            }
            ids.add(id.longValue());
        }
        return ids;
    }

    /** An answer opening cannot use: an ERROR, because it means a bug or a mismatch, not an outage. */
    private static OrderUnavailable unreadable(String why) {
        log.error("{} gave an answer conversation-service cannot read: {}", SERVICE, why);
        return new OrderUnavailable();
    }

    /** The exception and its causes, by class only: a message can hold a URL or a header. */
    private static String classes(Throwable failure) {
        StringBuilder classes = new StringBuilder(failure.getClass().getSimpleName());
        Throwable cause = failure.getCause();
        for (int depth = 0; cause != null && depth < 5; depth++, cause = cause.getCause()) {
            classes.append(" < ").append(cause.getClass().getSimpleName());
        }
        return classes.toString();
    }

    private record Answer(int status, byte[] body, boolean tooLarge) {
    }
}
