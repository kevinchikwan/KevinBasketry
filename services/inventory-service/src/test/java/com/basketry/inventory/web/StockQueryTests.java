package com.basketry.inventory.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.inventory.support.InventoryServiceTestBase;
import com.basketry.inventory.support.TestTokens;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.json.JsonCompareMode;

/** GET /stock and GET /stock/{productId} (FR-M4; DESIGN.md Section 3, inventory-service). */
class StockQueryTests extends InventoryServiceTestBase {

    private static final String OWNER = TestTokens.merchant(10, MERCHANT);

    @BeforeEach
    void stockOfTwoMerchants() {
        givenStock(41, 3);
        givenStock(43, 5);
        givenStock(42, 3_000_000_000L); // above an int: proves the long all the way to JSON
        jdbc.update("INSERT INTO stock_level (product_id, merchant_id, quantity, created_at, updated_at)"
                + " VALUES (50, 4, 9, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
    }

    @Test
    void aMerchantGetsItsOwnProductWithTheQuantityAsALong() throws Exception {
        perform(bearer(get("/stock/42"), OWNER))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"productId\":42,\"merchantId\":3,\"quantity\":3000000000}",
                        JsonCompareMode.STRICT));
    }

    @Test
    void aMerchantListsOnlyItsOwnProductsInProductOrder() throws Exception {
        perform(bearer(get("/stock"), OWNER))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"content":[{"productId":41,"merchantId":3,"quantity":3},
                                    {"productId":42,"merchantId":3,"quantity":3000000000},
                                    {"productId":43,"merchantId":3,"quantity":5}],
                         "page":0,"size":20,"totalElements":3,"totalPages":1}""", JsonCompareMode.STRICT));
    }

    @Test
    void anAdminListsEveryProductOrOneMerchants() throws Exception {
        perform(bearer(get("/stock"), TestTokens.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.content[3].productId").value(50));
        perform(bearer(get("/stock").param("merchantId", "4"), TestTokens.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].merchantId").value(4));
    }

    @Test
    void pagingWorksAndAPagePastTheEndIsEmpty() throws Exception {
        perform(bearer(get("/stock").param("page", "1").param("size", "2"), OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].productId").value(43))
                .andExpect(jsonPath("$.totalPages").value(2));
        perform(bearer(get("/stock").param("page", "5"), OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.totalElements").value(3));
    }

    /**
     * A page whose offset overflows an int at size 100: a 400 naming the
     * parameter and its range, never the value, at every size and for anyone
     * (a buyer too, who got a 403, as for every invalid parameter). At size 100
     * it was a 500; at size 1, an empty 200. The last page allowed is
     * still a 200. Mutations: the check removed; the cap one higher; the cap
     * only for an offset that overflows; the check after the capability.
     */
    @ParameterizedTest(name = "{0}, page {1}, size {2}")
    @CsvSource({"merchant,21474837,100", "merchant,21474837,1", "merchant,2147483647,100", "merchant,2147483647,20",
            "admin,21474837,100", "admin,21474837,1", "buyer,21474837,100", "buyer,21474837,1"})
    void aPageAboveTheCapIs400ForAnyone(String caller, String page, String size) throws Exception {
        String violation = "page must be a whole number from 0 to 21474836.";
        String token = switch (caller) {
            case "merchant" -> OWNER;
            case "admin" -> TestTokens.admin();
            default -> TestTokens.buyer(20);
        };

        String answer = perform(bearer(get("/stock").param("page", page).param("size", size), token))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertThat(answer).isEqualTo("{\"detail\":\"" + violation + "\",\"instance\":\"/stock\","
                + "\"status\":400,\"title\":\"Bad Request\",\"violations\":[\"" + violation + "\"]}");
    }

    /** Mutation: the cap one lower. */
    @Test
    void theLastPageAllowedIsAnEmptyPageAtEverySize() throws Exception {
        for (String size : List.of("1", "100")) {
            for (String token : List.of(OWNER, TestTokens.admin())) {
                perform(bearer(get("/stock").param("page", "21474836").param("size", size), token))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.content.length()").value(0))
                        .andExpect(jsonPath("$.page").value(21474836));
            }
        }
    }

    /** With another parameter out of range, Spring's own answer stays. Mutation: size's rule removed. */
    @Test
    void aPageAboveTheCapWithAnInvalidSizeKeepsSpringsAnswer() throws Exception {
        perform(bearer(get("/stock").param("page", "21474837").param("size", "101"), OWNER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failure"))
                .andExpect(jsonPath("$.violations").doesNotExist());
    }

    /** Out of range is a 400, never clamped; also for a caller who would get 403. */
    @Test
    void invalidParametersAreA400BeforeAnyCapabilityCheck() throws Exception {
        String buyer = TestTokens.buyer(20);
        for (String[] param : new String[][] {{"page", "-1"}, {"size", "0"}, {"size", "101"}, {"merchantId", "0"},
                {"page", "x"}}) {
            perform(bearer(get("/stock").param(param[0], param[1]), buyer)).andExpect(status().isBadRequest());
        }
        perform(bearer(get("/stock/0"), buyer)).andExpect(status().isBadRequest());
        perform(bearer(get("/stock/abc"), buyer)).andExpect(status().isBadRequest());
    }

    /** The merchantId claim counts only with the MERCHANT capability (identity drops MERCHANT when deactivated). */
    @Test
    void aMerchantIdClaimWithoutTheMerchantCapabilityGivesNoAccess() throws Exception {
        String odd = TestTokens.sign(TestTokens.KEY, 10, java.util.List.of("BUYER"), MERCHANT,
                java.time.Instant.now().plusSeconds(3600));

        perform(bearer(get("/stock/42"), odd)).andExpect(status().isForbidden());
        perform(bearer(get("/stock"), odd)).andExpect(status().isForbidden());
    }

    /** Only an admin can tell a missing product from another merchant's. */
    @Test
    void aMissingProductIs404ForAnAdminAnd403ForAMerchant() throws Exception {
        perform(bearer(get("/stock/999"), TestTokens.admin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
        perform(bearer(get("/stock/999"), OWNER)).andExpect(status().isForbidden());
        perform(bearer(get("/stock/50"), OWNER))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Only an admin or the merchant that owns the stock can view it."));
    }
}
