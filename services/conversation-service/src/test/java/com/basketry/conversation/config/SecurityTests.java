package com.basketry.conversation.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.ConversationServiceTestBase;
import com.basketry.conversation.support.TestTokens;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The chain (DESIGN.md Section 3, conversation-service): every path but health
 * needs a valid bearer token from identity-service; a missing, malformed,
 * expired or foreign token is a bare 401, before anything else. CORS for the
 * portals' origin.
 */
@AutoConfigureMockMvc
class SecurityTests extends ConversationServiceTestBase {

    private static final String MESSAGES = "/orders/ORD-ABCDEFGHIJKLMNOPQRST/threads/3/messages";

    @Autowired
    private MockMvc mvc;

    private static MockHttpServletRequestBuilder[] everyPath() {
        return new MockHttpServletRequestBuilder[] {
            post(MESSAGES).contentType("application/json").content("{\"body\":\"hi\"}"),
            get("/orders/ORD-ABCDEFGHIJKLMNOPQRST/threads"), get("/threads"), get("/actuator/env"), get("/nothing")};
    }

    private static String signed(RSAKey key, String subject, Date expiresAt) throws JOSEException {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                new JWTClaimsSet.Builder().subject(subject).issueTime(new Date(expiresAt.getTime() - 3_600_000))
                        .expirationTime(expiresAt).claim("capabilities", List.of("BUYER")).build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    /**
     * No token: a bare 401 asking for a bearer token, on every path but health,
     * with no body. Mutation: {@code anyRequest().permitAll()} (a path with no
     * endpoint is then a 404).
     */
    @Test
    void withoutATokenEveryPathIs401() throws Exception {
        for (MockHttpServletRequestBuilder request : everyPath()) {
            mvc.perform(request)
                    .andExpect(status().isUnauthorized())
                    // Spring Security 7 adds resource_metadata after the scheme.
                    .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")))
                    .andExpect(content().string(""));
        }
    }

    /**
     * Not a token, a token signed by a key identity-service does not publish,
     * and an expired one: 401 invalid_token. No mutation: the checks are Spring
     * Security's own; this pins that they are in the chain.
     */
    @Test
    void aTokenThatIsNotValidIs401() throws Exception {
        String expired = signed(TestTokens.KEY, "12", new Date(System.currentTimeMillis() - 120_000));
        String foreign = signed(TestTokens.newKey(), "12", new Date(System.currentTimeMillis() + 3_600_000));
        for (String token : List.of("not-a-jwt", expired, foreign)) {
            mvc.perform(get("/threads").header("Authorization", "Bearer " + token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate",
                            org.hamcrest.Matchers.startsWith("Bearer error=\"invalid_token\"")));
        }
    }

    /** A valid token opens the chain: a path with no endpoint is then Spring's 404. */
    @Test
    void aValidTokenPassesTheChain() throws Exception {
        mvc.perform(get("/nothing").header("Authorization", "Bearer " + TestTokens.buyer(12)))
                .andExpect(status().isNotFound());
    }

    /**
     * A preflight from the portals' origin is answered before authentication,
     * with GET and POST, Authorization and Content-Type; any other origin is
     * refused. A real request's answer exposes Location. Mutations:
     * Content-Type left out of the allowed headers; Location not exposed.
     */
    @Test
    void corsForThePortalsOrigin() throws Exception {
        mvc.perform(options(MESSAGES)
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Methods", "GET,POST"))
                .andExpect(header().string("Access-Control-Allow-Headers", "authorization, content-type"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(options(MESSAGES)
                        .header("Origin", "http://evil.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/nothing").header("Origin", "http://localhost:5173")
                        .header("Authorization", "Bearer " + TestTokens.buyer(12)))
                .andExpect(header().string("Access-Control-Expose-Headers", "Location"));
    }
}
