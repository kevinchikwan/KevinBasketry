package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.TestTokens;
import com.basketry.conversation.support.WebTestBase;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The order of the answers of POST .../messages (DESIGN.md Section 3,
 * conversation-service): 401 or 503 for the token, then 403 from the token
 * alone (the body never read), then 415, then 413, then one 400 for the path
 * and the body, then the lookups. Each test sends something that breaks a
 * later rule too, so an answer from the wrong step fails it.
 */
class SendMessageAnswersTests extends WebTestBase {

    private static final String TOO_LARGE = "{\"body\":\"" + "x".repeat(40_000) + "\"}";

    private ResultActions raw(String token, String contentType, byte[] body) throws Exception {
        var request = messages(REFERENCE, "3").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).content(body);
        if (contentType != null) {
            request.contentType(contentType);
        }
        return mvc.perform(request);
    }

    private ResultActions raw(String token, String contentType, String body) throws Exception {
        return raw(token, contentType, body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * A sub that is not an account id is a 401 before anything else, an
     * Admin's included. Mutation: the Admin 403 decided before the sub.
     */
    @Test
    void aSubThatIsNotAnAccountIs401First() throws Exception {
        for (String subject : List.of("abc", "0", "-12")) {
            raw(TestTokens.sign(subject, List.of("ADMIN"), null), "text/plain", TOO_LARGE)
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate", "Bearer error=\"invalid_token\""))
                    .andExpect(jsonPath("$.detail").value("The token is not valid."));
        }
    }

    /**
     * An Admin token is a 403 before the body is read: a body too large, of
     * the wrong type, or not JSON changes nothing. An Admin token whose sub
     * equals the order's buyer id is refused the same way, with no call to
     * order-service. Mutations: the body read before the 403s (413); the
     * Admin rule removed (the second 403's detail).
     */
    @Test
    void anAdminTokenIs403BeforeTheBodyIsRead() throws Exception {
        givenTheOrder();
        String admin = TestTokens.admin();
        String adminWithTheBuyersId = TestTokens.sign(Long.toString(BUYER), List.of("ADMIN"), null);

        for (ResultActions answer : List.of(raw(admin, "application/json", TOO_LARGE),
                raw(admin, "text/plain", "x"), raw(admin, "application/json", "{not json"),
                send(adminWithTheBuyersId, body("Hello")))) {
            answer.andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.detail").value("An Admin token cannot send messages."));
        }
        assertThat(orderService.calls()).isEmpty();
        assertThat(threads()).isZero();
    }

    /**
     * A token with neither BUYER nor this thread's merchant is a 403 before the
     * body is read. Mutation: the rule removed (the order lookup's 404).
     */
    @Test
    void aTokenWithNeitherBuyerNorTheMerchantIs403() throws Exception {
        givenTheOrder();
        for (String token : List.of(TestTokens.sign("12", List.of(), null),
                TestTokens.sign("12", List.of("MERCHANT"), OTHER_MERCHANT))) {
            raw(token, "application/json", TOO_LARGE)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.detail")
                            .value("Sending a message needs a buyer account or the thread's merchant."));
        }
        assertThat(orderService.calls()).isEmpty();
    }

    /**
     * Only JSON in UTF-8 (application/json or application/*+json), before the
     * size is looked at. Mutations: the type check removed; the charset check
     * removed.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "text/plain", "application/xml", "application/x-www-form-urlencoded",
            "application/json;charset=ISO-8859-1", "application/json;charset=UTF-16", "application/*",
            "not a type"})
    void anythingButJsonInUtf8Is415(String contentType) throws Exception {
        raw(BUYER_JWT, contentType.isEmpty() ? null : contentType, TOO_LARGE)
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.detail").value("The body must be application/json in UTF-8."));
    }

    /** JSON with a UTF-8 charset (any case, quoted or not) or a +json type is read. */
    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/json;charset=UTF-8", "application/json; charset=utf-8",
            "application/json;charset=\"UTF-8\"", "application/vnd.basketry+json", "APPLICATION/JSON"})
    void jsonInUtf8IsRead(String contentType) throws Exception {
        givenTheOrder();

        raw(BUYER_JWT, contentType, body("Hello")).andExpect(status().isCreated());
    }

    /**
     * 32 KB is read; one byte more is 413 BODY_TOO_LARGE, before the 400, and
     * the connection is closed. Mutation: {@code >=} for {@code >} (the body at
     * the limit refused).
     */
    @Test
    void aBodyOver32KbIs413() throws Exception {
        givenTheOrder();
        String atTheLimit = body("Hello") + " ".repeat(MessageController.MAX_BODY_BYTES - body("Hello").length());

        raw(BUYER_JWT, "application/json", atTheLimit).andExpect(status().isCreated());
        raw(BUYER_JWT, "application/json", atTheLimit + " ")
                .andExpect(status().isContentTooLarge())
                .andExpect(header().string("Connection", "close"))
                .andExpect(jsonPath("$.code").value("BODY_TOO_LARGE"));
        raw(BUYER_JWT, "application/json", "{not json" + " ".repeat(40_000))
                .andExpect(status().isContentTooLarge());
        assertThat(messages()).isEqualTo(1);
    }

    /**
     * The path and the body are one 400 naming every broken rule, in a fixed
     * order, before any lookup. Mutation: the reference check removed.
     */
    @Test
    void thePathAndTheBodyAreOne400() throws Exception {
        send(BUYER_JWT, "ORD-1", "03", "{\"x\":1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The message breaks 4 rule(s)."))
                .andExpect(jsonPath("$.violations").value(org.hamcrest.Matchers.contains(
                        "reference must be ORD- and 20 characters of A-Z and 2-7.",
                        "merchantId must be a whole number above 0.",
                        "1 unknown field(s), with a name that is not shown.",
                        "body is required.")));
        assertThat(orderService.calls()).isEmpty();
    }

    /**
     * merchantId as written: a whole number above 0, no sign, no leading zero,
     * no fraction, within a long. Mutation: a leading zero accepted.
     */
    @ParameterizedTest
    @ValueSource(strings = {"0", "03", "-3", "+3", "3.0", "3e0", "abc", "9223372036854775808",
            "99999999999999999999"})
    void aMerchantIdNotWrittenPlainlyIs400(String merchantId) throws Exception {
        givenTheOrder();

        send(BUYER_JWT, REFERENCE, merchantId, body("Hello"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.violations[0]").value("merchantId must be a whole number above 0."));
        assertThat(orderService.calls()).isEmpty();
    }

    /** The largest id a long holds is a merchant id (order-service then decides). */
    @Test
    void theLargestLongIsAMerchantId() throws Exception {
        givenTheOrder();

        send(BUYER_JWT, REFERENCE, "9223372036854775807", body("Hello"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MERCHANT_NOT_IN_ORDER"));
    }

    /**
     * Lower-case and other malformed references are a 400 for anyone, with no
     * call. Spring's path matching never sees an encoded slash here.
     */
    @ParameterizedTest
    @ValueSource(strings = {"ord-ABCDEFGHIJKLMNOPQRST", "ORD-ABCDEFGHIJKLMNOPQRS1", "ORD-ABCDEFGHIJKLMNOPQRS8",
            "ORD-ABCDEFGHIJKLMNOPQRSTU", "XRD-ABCDEFGHIJKLMNOPQRST"})
    void aMalformedReferenceIs400(String reference) throws Exception {
        send(MERCHANT_JWT, reference, "3", body("Hello"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.violations[0]").value("reference must be ORD- and 20 characters of A-Z and 2-7."));
        assertThat(orderService.calls()).isEmpty();
    }

    /** Only POST: another method is Spring's 405, as a problem detail. */
    @Test
    void anotherMethodIs405() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/orders/" + REFERENCE + "/threads/3/messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + BUYER_JWT))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405));
    }
}
