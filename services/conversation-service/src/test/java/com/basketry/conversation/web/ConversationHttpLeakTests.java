package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.ConversationServiceTestBase;
import com.basketry.conversation.support.LogCanaries;
import com.basketry.conversation.support.LogLevelsRestored;
import com.basketry.conversation.support.TestTokens;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * A message body is personal data and the caller's bearer token is forwarded
 * to order-service (DESIGN.md Section 3, conversation-service, Logging): over
 * real HTTP, neither is in any log line, and the body is in no answer, while
 * Spring's web layer, Spring Security, the HTTP client and our packages log at
 * TRACE, Tomcat (org.apache.catalina, where its DEBUG lines are) and the
 * persistence layer (Hibernate, Spring's JDBC) at DEBUG; Spring's transaction
 * and JPA support stay held at INFO (application.yml). Through opening a thread, a buyer's reply, a
 * merchant's reply and a reopen; each 401, 403 (the body never read), 415,
 * 413 (chunked too), 400, 404 and 409; and order-service answering 404, 401,
 * 503, 500 and nonsense. Every logger turned up here must have logged a line
 * (LogCanaries), so an empty capture cannot pass; the levels are put back
 * afterwards (LogLevelsRestored). Its own context (basketry.test.context).
 *
 * <p>Not covered: the JDK HttpClient's own debug output, which goes to
 * System.Logger only with -Djdk.internal.httpclient.debug=true, and the
 * persistence layer's TRACE, where Hibernate prints bound values (held at INFO
 * in application.yml, ApplicationFileTests).
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "logging.level.org.springframework.web=TRACE",
        "logging.level.org.springframework.security=TRACE",
        "logging.level.com.basketry=TRACE",
        "logging.level.org.apache.catalina=DEBUG",
        "logging.level.org.hibernate=DEBUG",
        "logging.level.org.springframework.jdbc=DEBUG",
        "logging.pattern.console=" + LogCanaries.PATTERN,
        "basketry.test.context=http-leak"})
class ConversationHttpLeakTests extends ConversationServiceTestBase {

    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.springframework.web",
            "org.springframework.security", "com.basketry", "org.apache.catalina", "org.hibernate",
            "org.springframework.jdbc");

    private static final String SENTINEL = "LEAKSENTINEL";
    private static final String REFERENCE = "ORD-ABCDEFGHIJKLMNOPQRST";
    private static final String BUYER_JWT = TestTokens.buyer(12);
    private static final String MERCHANT_JWT = TestTokens.merchant(30, 3);
    private static final String OTHER_BUYER_JWT = TestTokens.buyer(99);
    private static final String ADMIN_JWT = TestTokens.admin();
    private static final String NO_CAPABILITY_JWT = TestTokens.sign("12", List.of(), null);
    private static final String BAD_SUB_JWT = TestTokens.sign("abc", List.of("BUYER"), null);

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final Map<String, HttpResponse<String>> answers = new LinkedHashMap<>();

    private static String body(String text) {
        return "{\"body\":\"" + text + "\"}";
    }

    private void post(String name, String token, String contentType, String merchantId, byte[] body,
                      boolean chunked) throws Exception {
        HttpRequest.BodyPublisher publisher = chunked
                ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))
                : HttpRequest.BodyPublishers.ofByteArray(body);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/orders/"
                + REFERENCE + "/threads/" + merchantId + "/messages")).POST(publisher);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        answers.put(name, client.send(request.build(), HttpResponse.BodyHandlers.ofString()));
    }

    private void post(String name, String token, String json) throws Exception {
        post(name, token, "application/json", "3", json.getBytes(StandardCharsets.UTF_8), false);
    }

    private static boolean holdsTheBody(String text) {
        return text.toUpperCase(Locale.ROOT).contains(SENTINEL);
    }

    /**
     * Mutations, each made to fail this test: the controller logs the
     * Authorization header; the controller logs the body read; MessageRequest
     * logs the body; MessageService logs the body; OrderClient logs the
     * header it forwards; a 400 violation quotes the body; application.yml no
     * longer holds org.hibernate.orm.core (Hibernate's entity lines); the read
     * check on a chunked body removed (a 400 instead of 413).
     */
    @Test
    void theBodyAndTheTokenAreInNoLogLine(CapturedOutput output) throws Exception {
        orderService.givenOrder(REFERENCE, 12, 3, 5);
        String sentinel = SENTINEL + " personal text";

        // Success: opening, the buyer's reply, the merchant's reply, a reopen.
        post("open", BUYER_JWT, body(sentinel));
        post("reply", BUYER_JWT, body(sentinel + " again"));
        post("merchant reply", MERCHANT_JWT, body(sentinel + " from the shop"));
        jdbc.update("UPDATE thread SET status = 'RESOLVED', resolved_at = last_message_at");
        post("reopen", BUYER_JWT, body(sentinel + " reopened"));
        // 401 and 403, the body never read.
        post("no token", null, "application/json", "3", body(sentinel).getBytes(StandardCharsets.UTF_8), false);
        post("bad sub", BAD_SUB_JWT, body(sentinel));
        post("admin", ADMIN_JWT, body(sentinel));
        post("no capability", NO_CAPABILITY_JWT, body(sentinel));
        // 415 and 413.
        post("text/plain", BUYER_JWT, "text/plain", "3", sentinel.getBytes(StandardCharsets.UTF_8), false);
        byte[] large = body(sentinel.repeat(3000)).getBytes(StandardCharsets.UTF_8);
        post("too large", BUYER_JWT, "application/json", "3", large, false);
        post("too large, chunked", BUYER_JWT, "application/json", "3", large, true);
        // 400s: the sentinel as a field name, a value, a wrong type, and in each body rule.
        post("unknown name", BUYER_JWT, "{\"body\":\"a\",\"" + SENTINEL + "\":1}");
        post("unknown value", BUYER_JWT, "{\"body\":\"a\",\"x\":\"" + sentinel + "\"}");
        post("wrong type", BUYER_JWT, "{\"body\":5,\"x\":\"" + sentinel + "\"}");
        post("repeated", BUYER_JWT, "{\"body\":\"" + sentinel + "\",\"body\":\"" + sentinel + "\"}");
        post("trailing", BUYER_JWT, body(sentinel) + "\"" + sentinel + "\"");
        post("NUL", BUYER_JWT, body(sentinel + "\\" + "u0000"));
        post("control", BUYER_JWT, body(sentinel + "\\" + "u0007"));
        post("too long", BUYER_JWT, body(sentinel + "x".repeat(2000)));
        post("not UTF-8", BUYER_JWT, "application/json", "3",
                (body(sentinel).replace("}", "") + (char) 0xFF + "}").getBytes(StandardCharsets.ISO_8859_1), false);
        post("bad path", BUYER_JWT, "application/json", "03", body(sentinel).getBytes(StandardCharsets.UTF_8), false);
        // 404s and 409.
        post("thread not found", TestTokens.merchant(31, 5), "application/json", "5",
                body(sentinel).getBytes(StandardCharsets.UTF_8), false);
        post("another buyer", OTHER_BUYER_JWT, body(sentinel));
        jdbc.update("UPDATE thread SET message_count = 500");
        post("full", BUYER_JWT, body(sentinel));
        // order-service's answers on opening (merchant 5's thread does not exist yet).
        orderService.givenOrder(REFERENCE, 12, 3);
        post("merchant not in order", BUYER_JWT, "application/json", "5",
                body(sentinel).getBytes(StandardCharsets.UTF_8), false);
        List<String> orderAnswers = List.of("404|{}", "401|", "503|{}", "500|{}", "200|not json");
        for (String answer : orderAnswers) {
            int bar = answer.indexOf('|');
            orderService.answer(Integer.parseInt(answer.substring(0, bar)), answer.substring(bar + 1));
            post("order-service " + answer, BUYER_JWT, "application/json", "5",
                    body(sentinel).getBytes(StandardCharsets.UTF_8), false);
        }

        Map<String, Integer> statuses = new LinkedHashMap<>();
        answers.forEach((name, response) -> statuses.put(name, response.statusCode()));
        assertThat(new ArrayList<>(statuses.values())).as(statuses.toString()).containsExactly(
                201, 201, 201, 201,
                401, 401, 403, 403,
                415, 413, 413,
                400, 400, 400, 400, 400, 400, 400, 400, 400, 400,
                404, 404, 409,
                404, 404, 401, 503, 503, 503);
        // An empty capture would pass the checks below: each logger turned up here logged.
        LogCanaries.assertEachLogged(output.getAll(), "org.springframework.web.servlet",
                "org.springframework.web.client", "org.springframework.security",
                "com.basketry.conversation.order", "com.basketry.conversation.thread",
                "org.apache.catalina", "org.hibernate", "org.springframework.jdbc");
        String logged = output.getAll();
        assertThat(holdsTheBody(logged)).as("a log line holds the body").isFalse();
        for (String token : List.of(BUYER_JWT, MERCHANT_JWT, OTHER_BUYER_JWT, ADMIN_JWT, NO_CAPABILITY_JWT,
                BAD_SUB_JWT)) {
            assertThat(logged).as("a log line holds a bearer token").doesNotContain(token)
                    .doesNotContain(token.substring(token.lastIndexOf('.') + 1));
        }
        answers.forEach((name, response) ->
                assertThat(holdsTheBody(response.body())).as("the answer to '%s' holds the body", name).isFalse());
        assertThat(orderService.calls()).extracting(call -> call.authorization())
                .allMatch(header -> header.equals("Bearer " + BUYER_JWT));
    }
}
