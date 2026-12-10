package com.basketry.conversation.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.basketry.conversation.config.DownstreamServices;
import com.basketry.conversation.order.OrderLookupException.OrderNotFound;
import com.basketry.conversation.order.OrderLookupException.OrderUnavailable;
import com.basketry.conversation.order.OrderLookupException.TokenRefused;
import com.basketry.conversation.support.FakeOrderService;
import com.basketry.conversation.support.TestTokens;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * OrderClient against a real HTTP server (DESIGN.md Section 3,
 * conversation-service, order-service client): what it sends, and how each
 * answer maps. No Spring context: the client is built as OrderClientConfig
 * builds it. Each WARN or ERROR is checked on the client's own logger.
 */
class OrderClientTests {

    private static final String REFERENCE = "ORD-ABCDEFGHIJKLMNOPQRST";
    private static final long BUYER = 12;
    private static final String TOKEN = TestTokens.buyer(BUYER);

    private static FakeOrderService orderService;

    private OrderClient client;
    private ListAppender<ILoggingEvent> logged;

    @BeforeAll
    static void startTheFake() {
        orderService = FakeOrderService.start();
    }

    @AfterAll
    static void stopTheFake() {
        orderService.close();
    }

    @BeforeEach
    void setUp() {
        orderService.reset();
        client = client(orderService.baseUrl(), Duration.ofSeconds(5));
        logged = new ListAppender<>();
        logged.start();
        ((Logger) LoggerFactory.getLogger(OrderClient.class)).addAppender(logged);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(OrderClient.class)).detachAppender(logged);
    }

    private static OrderClient client(String baseUrl, Duration readTimeout) {
        return new OrderClient(OrderClientConfig.restClient(
                new DownstreamServices.Endpoint(baseUrl, Duration.ofSeconds(2), readTimeout)),
                JsonMapper.builder().build());
    }

    private List<String> lines(Level level) {
        return logged.list.stream().filter(event -> event.getLevel() == level)
                .map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static String order(String merchants) {
        return "{\"reference\":\"" + REFERENCE + "\",\"status\":\"SUCCEEDED\",\"merchants\":" + merchants
                + ",\"lines\":[]}";
    }

    /**
     * One GET to the configured URL's /orders/{reference}?view=buyer, with the
     * Authorization header exactly as it came (a lower-case scheme included),
     * and the merchants of the buyer view. Mutations: the view parameter left
     * out (the fake answers 404); a header rebuilt as "Bearer " + token.
     */
    @Test
    void itAsksForTheBuyerViewWithTheCallersHeaderAsItCame() {
        orderService.givenOrder(REFERENCE, BUYER, 3, 5);

        assertThat(client.merchantsOf(REFERENCE, "bearer " + TOKEN)).containsExactly(3L, 5L);

        assertThat(orderService.calls()).singleElement().satisfies(call -> {
            assertThat(call.method()).isEqualTo("GET");
            assertThat(call.uri()).isEqualTo("/orders/" + REFERENCE + "?view=buyer");
            assertThat(call.authorization()).isEqualTo("bearer " + TOKEN);
        });
        assertThat(logged.list).isEmpty();
    }

    /** Mutation: 404 not mapped (OrderUnavailable). */
    @Test
    void notFoundIsOrderNotFound() {
        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN)).isInstanceOf(OrderNotFound.class);
        assertThat(logged.list).isEmpty();
    }

    /** The token expired in between. Mutation: 401 not mapped (OrderUnavailable with an ERROR). */
    @Test
    void unauthorizedIsTokenRefused() {
        orderService.answer(401, "");

        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN)).isInstanceOf(TokenRefused.class);
        assertThat(logged.list).isEmpty();
    }

    /** An outage: a WARN. Mutation: 503 not mapped (an ERROR instead). */
    @Test
    void serviceUnavailableIsAWarn() {
        orderService.answer(503, "{}");

        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.WARN)).containsExactly("order-service answered 503");
        assertThat(lines(Level.ERROR)).isEmpty();
    }

    /** A status order-service never sends for a valid call: an ERROR, never guessed. */
    @ParameterizedTest
    @ValueSource(ints = {500, 400, 403, 405, 204, 201})
    void anyOtherStatusIsAnError(int status) {
        orderService.answer(status, status == 204 ? "" : "{}");

        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.ERROR))
                .containsExactly("order-service answered " + status + ", which it never sends for a valid call");
    }

    /**
     * A redirect is never followed, so the token goes to the configured host
     * only: the other host gets no call. Mutation: {@code Redirect.NEVER}
     * changed to {@code ALWAYS}.
     */
    @Test
    void aRedirectIsNeverFollowed() {
        try (FakeOrderService elsewhere = FakeOrderService.start()) {
            elsewhere.givenOrder(REFERENCE, BUYER, 3);
            orderService.answer(302, new byte[0],
                    Map.of("Location", elsewhere.baseUrl() + "/orders/" + REFERENCE + "?view=buyer"));

            assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                    .isInstanceOf(OrderUnavailable.class);
            assertThat(elsewhere.calls()).isEmpty();
            assertThat(lines(Level.ERROR)).containsExactly(
                    "order-service answered 302, which it never sends for a valid call");
        }
    }

    /**
     * A reference not of order-service's form never reaches a URL. Mutation:
     * the format check removed (the request is sent).
     */
    @ParameterizedTest
    @ValueSource(strings = {"ORD-abcdefghijklmnopqrst", "../actuator/env", "ORD-ABCDEFGHIJKLMNOPQRS/",
            "ORD-ABCDEFGHIJKLMNOPQRS?", "ORD-ABCDEFGHIJKLMNOPQRSTU", ""})
    void aReferenceIsCheckedBeforeTheUrl(String reference) {
        assertThatThrownBy(() -> client.merchantsOf(reference, "Bearer " + TOKEN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(orderService.calls()).isEmpty();
    }

    /** A timeout: a WARN naming only the exception classes. */
    @Test
    void aTimeoutIsAWarn() {
        OrderClient impatient = client(orderService.baseUrl(), Duration.ofMillis(300));
        orderService.givenOrder(REFERENCE, BUYER, 3);
        orderService.answerAfter(Duration.ofSeconds(2));

        assertThatThrownBy(() -> impatient.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.WARN)).singleElement()
                .satisfies(line -> assertThat(line).startsWith("order-service did not answer: ")
                        .doesNotContain("127.0.0.1").doesNotContain(TOKEN));
    }

    /** A refused connection: a WARN naming only the exception classes. */
    @Test
    void aRefusedConnectionIsAWarn() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            closedPort = socket.getLocalPort();
        }
        OrderClient unreachable = client("http://127.0.0.1:" + closedPort, Duration.ofSeconds(5));

        assertThatThrownBy(() -> unreachable.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.WARN)).singleElement()
                .satisfies(line -> assertThat(line).startsWith("order-service did not answer: ")
                        .doesNotContain(Integer.toString(closedPort)));
    }

    /**
     * A 200 that breaks a rule is an ERROR naming the rule, never guessed.
     * Mutations: STRICT_DUPLICATE_DETECTION left out (the repeated reference
     * passes); the reference comparison removed (another order passes); the
     * above-0 check on merchantId removed.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "not json",
        "[]",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[{\"merchantId\":3}]} {}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\","
                + "\"merchants\":[{\"merchantId\":3}]}",
        "{\"reference\":\"ORD-ZZZZZZZZZZZZZZZZZZZZ\",\"merchants\":[{\"merchantId\":3}]}",
        "{\"merchants\":[{\"merchantId\":3}]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\"}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":{}}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[3]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[{\"merchantId\":\"3\"}]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[{\"merchantId\":3.5}]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[{\"merchantId\":0}]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[{\"merchantId\":-3}]}",
        "{\"reference\":\"ORD-ABCDEFGHIJKLMNOPQRST\",\"merchants\":[{\"id\":3}]}"})
    void anAnswerThatBreaksARuleIsAnError(String body) {
        orderService.answer(200, body);

        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.ERROR)).singleElement()
                .satisfies(line -> assertThat(line)
                        .startsWith("order-service gave an answer conversation-service cannot read: "));
    }

    /** Bytes that are not UTF-8 (a lone continuation byte in a string). */
    @Test
    void anAnswerThatIsNotUtf8IsAnError() {
        byte[] body = order("[{\"merchantId\":3}]").replace("SUCCEEDED", "SUCCEEDED#").getBytes(StandardCharsets.UTF_8);
        body[new String(body, StandardCharsets.UTF_8).indexOf('#')] = (byte) 0x80;
        orderService.answer(200, body, Map.of());

        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.ERROR)).containsExactly(
                "order-service gave an answer conversation-service cannot read: its answer is not valid UTF-8");
    }

    /**
     * At most 256 KB is read: an answer of exactly that size is read, one byte
     * more is an ERROR. Mutation: the size check removed (the padded answer is
     * read).
     */
    @Test
    void anAnswerOver256KbIsAnError() {
        String valid = order("[{\"merchantId\":3}]");
        byte[] atTheCap = (valid + " ".repeat(OrderClient.MAX_ANSWER_BYTES - valid.length()))
                .getBytes(StandardCharsets.UTF_8);
        orderService.answer(200, atTheCap, Map.of());
        assertThat(client.merchantsOf(REFERENCE, "Bearer " + TOKEN)).containsExactly(3L);

        byte[] over = (valid + " ".repeat(OrderClient.MAX_ANSWER_BYTES + 1 - valid.length()))
                .getBytes(StandardCharsets.UTF_8);
        orderService.answer(200, over, Map.of());
        assertThatThrownBy(() -> client.merchantsOf(REFERENCE, "Bearer " + TOKEN))
                .isInstanceOf(OrderUnavailable.class);
        assertThat(lines(Level.ERROR)).containsExactly("order-service gave an answer conversation-service cannot "
                + "read: its answer is larger than 262144 bytes");
    }

    /** Unknown fields are ignored; a merchant listed twice is one merchant. */
    @Test
    void otherFieldsAreIgnored() {
        orderService.answer(200, order("[{\"merchantId\":3,\"extra\":true},{\"merchantId\":3}]")
                .replace("\"lines\":[]", "\"lines\":[],\"anything\":{\"x\":1}"));

        assertThat(client.merchantsOf(REFERENCE, "Bearer " + TOKEN)).containsExactly(3L);
    }

    /**
     * The base URL comes from configuration and is checked at startup: an
     * absolute http or https URL with a host, and no user info, query or
     * fragment. Mutation: the query check removed.
     */
    @Test
    void theBaseUrlIsChecked() {
        for (String fine : List.of("http://localhost:8085", "https://orders.internal", "http://10.0.0.5:8085/")) {
            assertThat(OrderClientConfig.checkedBaseUrl(fine)).isEqualTo(fine);
        }
        for (String refused : java.util.Arrays.asList("", null, "localhost:8085", "/orders", "ftp://orders",
                "http://user:pass@orders", "http://orders?x=1", "http://orders#x", "http:///nohost", "http://a b")) {
            assertThatThrownBy(() -> OrderClientConfig.checkedBaseUrl(refused))
                    .as(String.valueOf(refused)).isInstanceOf(IllegalStateException.class);
        }
    }
}
