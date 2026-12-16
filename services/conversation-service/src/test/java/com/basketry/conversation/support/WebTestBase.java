package com.basketry.conversation.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * The endpoint tests: MockMvc through the real security chain, with tokens
 * verified against the fake JWKS, and the standard order: {@link #REFERENCE},
 * placed by account {@link #BUYER}, with merchants {@link #MERCHANT} and
 * {@link #OTHER_MERCHANT}. {@link #MERCHANT_JWT} is merchant 3's account 30.
 */
@AutoConfigureMockMvc
public abstract class WebTestBase extends ConversationServiceTestBase {

    public static final String REFERENCE = "ORD-ABCDEFGHIJKLMNOPQRST";
    public static final long BUYER = 12;
    public static final long MERCHANT = 3;
    public static final long OTHER_MERCHANT = 5;
    public static final long MERCHANT_ACCOUNT = 30;

    protected static final String BUYER_JWT = TestTokens.buyer(BUYER);
    protected static final String MERCHANT_JWT = TestTokens.merchant(MERCHANT_ACCOUNT, MERCHANT);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    protected MockMvc mvc;

    /** order-service has the standard order. */
    protected void givenTheOrder() {
        orderService.givenOrder(REFERENCE, BUYER, MERCHANT, OTHER_MERCHANT);
    }

    /** {"body": text}, written by Jackson. */
    protected static String body(String text) {
        return "{\"body\":" + JSON.writeValueAsString(text) + "}";
    }

    /** A JSON escape for one UTF-16 unit, built so no source file holds a backslash-u sequence. */
    protected static String u(int unit) {
        return "\\" + "u" + String.format("%04X", unit);
    }

    protected static MockHttpServletRequestBuilder messages(String reference, String merchantId) {
        return post("/orders/" + reference + "/threads/" + merchantId + "/messages");
    }

    /** POST .../messages with a bearer token and a JSON body. */
    protected ResultActions send(String token, String reference, String merchantId, String json) throws Exception {
        return mvc.perform(messages(reference, merchantId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType("application/json")
                .content(json));
    }

    /** POST to the standard order's thread with merchant 3. */
    protected ResultActions send(String token, String json) throws Exception {
        return send(token, REFERENCE, Long.toString(MERCHANT), json);
    }

    protected int threads() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM thread", Integer.class);
    }

    protected int messages() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM message", Integer.class);
    }

    /** A thread with merchant 3 on the standard order, opened by the buyer's first message. */
    protected void givenAThreadOpenedByTheBuyer() throws Exception {
        givenTheOrder();
        send(BUYER_JWT, body("Hello")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .status().isCreated());
    }

    protected void resolve() {
        jdbc.update("UPDATE thread SET status = 'RESOLVED', resolved_at = last_message_at");
    }
}
