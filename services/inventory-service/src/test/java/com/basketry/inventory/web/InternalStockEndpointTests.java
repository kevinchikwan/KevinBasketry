package com.basketry.inventory.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.inventory.support.InventoryServiceTestBase;
import com.basketry.inventory.support.TestTokens;
import java.net.URI;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.json.JsonCompareMode;

/** POST and GET /internal/stock, for catalog-service (rows 5 and 7 of the Day 10 review). */
class InternalStockEndpointTests extends InventoryServiceTestBase {

    private org.springframework.test.web.servlet.ResultActions create(String body) throws Exception {
        return perform(json(internal(post("/internal/stock")), body));
    }

    @Test
    void createIs201ThenTheSameMerchantGets200AndAnotherMerchant409() throws Exception {
        create("{\"productId\":42,\"merchantId\":3}")
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"productId\":42,\"merchantId\":3,\"quantity\":0,\"outcome\":\"CREATED\"}",
                        JsonCompareMode.STRICT));
        create("{\"productId\":42,\"merchantId\":3}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ALREADY_EXISTS"));
        create("{\"productId\":42,\"merchantId\":4}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRODUCT_OWNED_BY_OTHER_MERCHANT"));
        assertThat(stockLevels.findById(42L).orElseThrow().getMerchantId()).isEqualTo(3);
    }

    @Test
    void anInvalidCreateIsA400AndCreatesNothing() throws Exception {
        for (String body : new String[] {"{\"productId\":42}", "{\"merchantId\":3}", "{\"productId\":0,\"merchantId\":3}",
                "{\"productId\":42,\"merchantId\":-1}", "{\"productId\":\"42\",\"merchantId\":3}",
                "{\"productId\":42.0,\"merchantId\":3}", "{\"productId\":42,\"merchantId\":null}"}) {
            create(body).andExpect(status().isBadRequest());
        }
        create("{\"productId\":42,\"merchantId\":3,\"quantity\":5}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown field(s): quantity. Only productId and merchantId are"
                        + " accepted; a new product starts at 0."));
        assertThat(stockLevels.count()).isZero();
    }

    /** Unknown products are left out, repeats answered once, in product order, quantities as longs. */
    @Test
    void availabilityAnswersTheKnownProducts() throws Exception {
        givenStock(41, 0);
        givenStock(42, 3_000_000_000L);

        perform(internal(get("/internal/stock").param("productIds", "42,999,41,42")))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"content\":[{\"productId\":41,\"quantity\":0},"
                        + "{\"productId\":42,\"quantity\":3000000000}]}", JsonCompareMode.STRICT));
    }

    @Test
    void availabilityTakesOneToAHundredPositiveIds() throws Exception {
        String hundred = LongStream.rangeClosed(1, 100).mapToObj(Long::toString).collect(Collectors.joining(","));
        perform(internal(get("/internal/stock").param("productIds", hundred))).andExpect(status().isOk());
        for (String ids : new String[] {"", "0", "-1", "abc", hundred + ",101"}) {
            perform(internal(get("/internal/stock").param("productIds", ids))).andExpect(status().isBadRequest());
        }
        perform(internal(get("/internal/stock"))).andExpect(status().isBadRequest());
    }

    /**
     * An empty id, which arrives as null, also for a NUL character: a 400
     * naming the parameter, never its value (it was a 500, a
     * NullPointerException). Mutations: the check removed; empty ids ignored;
     * only the first id checked.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1,,2", "1,", ",", ",1", "%00", "1,%00"})
    void anEmptyIdIs400NamingTheParameter(String ids) throws Exception {
        String violation = "productIds must be 1 to 100 positive product ids.";

        String answer = perform(internal(get(URI.create("/internal/stock?productIds=" + ids))))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertThat(answer).isEqualTo("{\"detail\":\"" + violation + "\",\"instance\":\"/internal/stock\","
                + "\"status\":400,\"title\":\"Bad Request\",\"violations\":[\"" + violation + "\"]}");
    }

    /** With an id that breaks another rule, Spring's own answer stays. Mutation: the ids' @Min removed. */
    @Test
    void anEmptyIdNextToAnInvalidOneKeepsSpringsAnswer() throws Exception {
        perform(internal(get("/internal/stock").param("productIds", "0,,2")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failure"))
                .andExpect(jsonPath("$.violations").doesNotExist());
    }

    /** No key, a wrong key, or only a user JWT (even an admin's): the same bare 401, nothing created. */
    @Test
    void withoutTheKeyEverythingIsABare401() throws Exception {
        String body = "{\"productId\":42,\"merchantId\":3}";
        perform(json(post("/internal/stock"), body))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        perform(json(post("/internal/stock").header("X-Internal-Api-Key", API_KEY + "x"), body))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        perform(json(bearer(post("/internal/stock"), TestTokens.admin()), body))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        perform(bearer(get("/internal/stock").param("productIds", "42"), TestTokens.admin()))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        assertThat(stockLevels.count()).isZero();
    }

    /** A browser never gets CORS permission for /internal/**. */
    @Test
    void internalEndpointsSendNoCorsHeaders() throws Exception {
        perform(internal(get("/internal/stock").param("productIds", "42")).header("Origin", "http://localhost:5173"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }
}
