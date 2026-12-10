package com.basketry.conversation.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.ConversationServiceTestBase;
import com.basketry.conversation.support.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The only actuator endpoint is health, with no details and no token needed;
 * every other is a 401 without a token and a 404 with one (not exposed).
 */
@AutoConfigureMockMvc
class ActuatorTests extends ConversationServiceTestBase {

    @Autowired
    private MockMvc mvc;

    /**
     * Strict: a "components" or "details" member (database, disk) would fail it.
     * Mutations: {@code show-details: always}; health no longer permitted
     * without a token (401).
     */
    @Test
    void healthIsUpAndShowsNoDetails() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\",\"groups\":[\"liveness\",\"readiness\"]}",
                        JsonCompareMode.STRICT));
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    /** Mutation: {@code exposure.include: "*"}. */
    @Test
    void noOtherActuatorEndpointIsExposed() throws Exception {
        String token = TestTokens.buyer(12);
        for (String endpoint : new String[] {"env", "heapdump", "configprops", "beans", "loggers", "mappings"}) {
            mvc.perform(get("/actuator/" + endpoint)).andExpect(status().isUnauthorized());
            mvc.perform(get("/actuator/" + endpoint).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }
    }
}
