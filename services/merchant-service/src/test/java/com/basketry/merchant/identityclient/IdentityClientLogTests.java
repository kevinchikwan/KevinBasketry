package com.basketry.merchant.identityclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.merchant.support.MerchantServiceTestBase;
import com.basketry.merchant.support.TestTokens;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.servlet.ResultActions;

/**
 * What IdentityClient logs about a failed merchant-link: never identity-service's
 * own text (a 409's unknown code, a 400's detail) nor an I/O failure's message,
 * none of them ours to vouch for. Each answer is unchanged (the merchant stays
 * PENDING with its accountLinkError).
 */
@ExtendWith(OutputCaptureExtension.class)
class IdentityClientLogTests extends MerchantServiceTestBase {

    private static final String SENTINEL = "REMOTESENTINEL7Q";

    private ResultActions onboard() throws Exception {
        Map<String, Object> body = Map.of("name", "Corner Shop", "category", "Groceries", "kycVerified", true,
                "commissionRate", new BigDecimal("5.00"), "loginEmail", "shop@example.com",
                "initialPassword", "Init1al-Pass!");
        return mockMvc.perform(bearer(post("/merchants"), TestTokens.admin())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)));
    }

    /** Mutation: the line logs the code. */
    @Test
    void anUnknownConflictCodeIsNotLogged(CapturedOutput output) throws Exception {
        identityRefuses(HttpStatus.CONFLICT, conflict(SENTINEL));

        onboard().andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountLinkError.code").value("LINK_REJECTED"));

        assertThat(output.getAll()).contains("got 409 with an unknown code").doesNotContain(SENTINEL);
    }

    /** Mutation: the line logs the detail. */
    @Test
    void aBadRequestDetailIsNotLogged(CapturedOutput output) throws Exception {
        identityRefuses(HttpStatus.BAD_REQUEST, "{\"status\":400,\"detail\":\"" + SENTINEL + "\"}");

        onboard().andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountLinkError.code").value("LINK_REJECTED"));

        assertThat(output.getAll()).contains("got 400 that is not a password refusal").doesNotContain(SENTINEL);
    }

    /** Both attempts fail on I/O; each WARN names the class. Mutation: the line logs the exception's message. */
    @Test
    void anIoFailureIsLoggedByClassOnly(CapturedOutput output) throws Exception {
        expectLink(ExpectedCount.times(2)).andRespond(withException(new IOException(SENTINEL)));

        onboard().andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountLinkError.code").value("IDENTITY_UNAVAILABLE"));

        assertThat(output.getAll()).contains("could not reach identity-service: java.io.IOException")
                .doesNotContain(SENTINEL);
    }
}