package com.basketry.order.downstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.basketry.order.support.FakeServices;
import com.basketry.order.support.OrderServiceTestBase;
import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PromotionClient against docs/contracts/coupon-pricing.json, the file
 * promotion-service's PricingContractTests posts and checks the answers of
 * (ROADMAP A9). Here the file's answers are served to the client, which must
 * send exactly the file's request (field by field and scale by scale, the
 * merchants in merchantId order) and read each answer as the contract means
 * it. The file is found from this module's directory, as promotion-service
 * finds it from its own. A problem detail in the file has no "type" member
 * (Spring leaves out about:blank), so the client must not need one.
 *
 * <p>Mutations: the file's name misspelt here (the test fails rather than
 * running nothing); the request written with "merchantIds" for "merchants";
 * the merchants sent in descending merchantId order; COUPON_INACTIVE missing
 * from the client's reasons.
 */
class PromotionContractTests extends OrderServiceTestBase {

    /** Its own mapper: the contract is read when the test instance is made, before injection. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JsonNode contract = readContract();

    @org.springframework.beans.factory.annotation.Autowired
    private PromotionClient promotion;

    /** The request of the file, sent for its cart, and the ok answer read as its discounts. */
    @Test
    void theRequestIsTheContractsAndItsOkAnswerIsRead() {
        services.answer(FakeServices.PROMOTION, contract.at("/ok/status").intValue(),
                contract.at("/ok/body").toString());

        Map<Long, BigDecimal> discounts = promotion.discounts(contract.at("/request/code").stringValue(), cart());

        JsonNode sent = strict(services.calls(FakeServices.PROMOTION).getFirst().body());
        assertThat(sent).isEqualTo(contract.get("request"));
        Map<Long, BigDecimal> expected = new LinkedHashMap<>();
        for (JsonNode merchant : contract.at("/ok/body/merchants")) {
            expected.put(merchant.get("merchantId").longValue(), merchant.get("discount").decimalValue());
        }
        assertThat(discounts).containsExactlyEntriesOf(expected);
    }

    /** Every refusal of the file is a CouponRefusedException with that reason, whatever else its body holds. */
    @Test
    void everyRefusalOfTheContractCarriesItsReason() {
        List<String> reasons = new ArrayList<>();
        for (Map.Entry<String, JsonNode> refusal : contract.get("refusals").properties()) {
            assertThat(refusal.getValue().at("/body").has("type")).as("no type member").isFalse();
            services.answer(FakeServices.PROMOTION, refusal.getValue().get("status").intValue(),
                    refusal.getValue().get("body").toString());

            CouponRefusedException refused = catchThrowableOfType(CouponRefusedException.class,
                    () -> promotion.discounts(contract.at("/request/code").stringValue(), cart()));

            assertThat(refused).as(refusal.getKey()).isNotNull();
            reasons.add(refused.reason().name());
        }
        assertThat(reasons).containsExactly("COUPON_NOT_FOUND", "COUPON_INACTIVE", "COUPON_EXPIRED",
                "COUPON_NOT_APPLICABLE");
    }

    /** The file's merchants and subtotals, given in reverse so the client's own order is what is checked. */
    private SortedMap<Long, BigDecimal> cart() {
        SortedMap<Long, BigDecimal> cart = new TreeMap<>(java.util.Comparator.naturalOrder());
        List<JsonNode> merchants = new ArrayList<>();
        contract.at("/request/merchants").forEach(merchants::add);
        for (int i = merchants.size() - 1; i >= 0; i--) {
            cart.put(merchants.get(i).get("merchantId").longValue(), merchants.get(i).get("subtotal").decimalValue());
        }
        return cart;
    }

    /** Numbers as BigDecimal, so 25.50 and 25.5 differ: the scale on the wire is part of the contract. */
    private static JsonNode strict(String text) {
        return JSON.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
    }

    private static JsonNode readContract() {
        try {
            return strict(Files.readString(contractFile()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read the pricing contract", e);
        }
    }

    /** services/order-service/../../docs/contracts, from where this class was compiled to. */
    static Path contractFile() throws URISyntaxException {
        Path classes = Path.of(PromotionContractTests.class.getProtectionDomain().getCodeSource().getLocation()
                .toURI());
        for (Path dir = classes; dir != null; dir = dir.getParent()) {
            if (dir.getFileName() != null && dir.getFileName().toString().equals("order-service")
                    && Files.isRegularFile(dir.resolve("build.gradle.kts"))) {
                return dir.resolve("../../docs/contracts/coupon-pricing.json").normalize();
            }
        }
        throw new IllegalStateException("No order-service module above " + classes);
    }
}
