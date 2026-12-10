package com.basketry.conversation.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * identity-service cannot be reached, so a token's key cannot be fetched: a
 * 503, never a 401 (the token may be valid, and a 401 would log the user
 * out). Its own context, with identity-service at a closed port.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"basketry.identity.base-url=http://127.0.0.1:1",
        "basketry.identity.connect-timeout=1s"})
class JwksUnavailableTests {

    @Autowired
    private MockMvc mvc;

    /** Mutation: the failure handler not set on the bearer filter (401). */
    @Test
    void aTokenThatCannotBeCheckedIs503() throws Exception {
        mvc.perform(get("/threads").header("Authorization", "Bearer " + TestTokens.buyer(12)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.detail").value("Token verification is temporarily unavailable. Try again shortly."));
    }
}
