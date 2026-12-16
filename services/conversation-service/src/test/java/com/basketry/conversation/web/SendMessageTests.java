package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.basketry.conversation.support.TestTokens;
import com.basketry.conversation.support.WebTestBase;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;

/**
 * POST /orders/{reference}/threads/{merchantId}/messages (FR-B14, FR-M13,
 * FR-M14; DESIGN.md Section 3, conversation-service): who opens a thread,
 * who replies, what changes, and what order-service is asked.
 */
class SendMessageTests extends WebTestBase {

    private long lastMessageId() {
        return jdbc.queryForObject("SELECT MAX(id) FROM message", Long.class);
    }

    private Map<String, Object> thread() {
        return jdbc.queryForMap("SELECT * FROM thread");
    }

    /**
     * The buyer's first message opens the thread once order-service confirms
     * the order and the merchant: 201, Location, the thread and the message's
     * id, sender and time (microseconds, as stored), never the body. The body
     * is stored stripped, its inner line break kept. order-service is asked
     * once, with the caller's header. Mutations: the strip removed; the time
     * not truncated (nanoseconds in the answer); no Location.
     */
    @Test
    void aBuyersFirstMessageOpensTheThread() throws Exception {
        givenTheOrder();

        String answer = send(BUYER_JWT, body("  Hello\nthere \n"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/orders/" + REFERENCE + "/threads/3"))
                .andReturn().getResponse().getContentAsString();

        long id = lastMessageId();
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch("{\"thread\":{\"orderReference\":\""
                + REFERENCE + "\",\"merchantId\":3,\"status\":\"OPEN\",\"messageCount\":1,"
                + "\"createdAt\":\"2027-03-01T10:00:00.123456Z\",\"lastMessageAt\":\"2027-03-01T10:00:00.123456Z\","
                + "\"resolvedAt\":null},\"message\":{\"id\":" + id + ",\"senderType\":\"BUYER\","
                + "\"sentAt\":\"2027-03-01T10:00:00.123456Z\"}}", answer);
        assertThat(jdbc.queryForObject("SELECT body FROM message", String.class)).isEqualTo("Hello\nthere");
        assertThat(thread()).containsEntry("buyer_account_id", 12L).containsEntry("status", "OPEN")
                .containsEntry("message_count", 1);
        assertThat(orderService.calls()).singleElement().satisfies(call -> {
            assertThat(call.uri()).isEqualTo("/orders/" + REFERENCE + "?view=buyer");
            assertThat(call.authorization()).isEqualTo("Bearer " + BUYER_JWT);
        });
    }

    /**
     * A later message needs no call: the thread is the buyer's. Its id is the
     * next one, and the count and the last message time move. Mutation:
     * order-service asked again on a later message.
     */
    @Test
    void aLaterMessageNeedsNoCallToOrderService() throws Exception {
        givenAThreadOpenedByTheBuyer();
        long first = lastMessageId();
        clock.advance(Duration.ofSeconds(5));

        send(BUYER_JWT, body("Again"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.thread.messageCount").value(2))
                .andExpect(jsonPath("$.thread.lastMessageAt").value("2027-03-01T10:00:05.123456Z"))
                .andExpect(jsonPath("$.thread.createdAt").value("2027-03-01T10:00:00.123456Z"))
                .andExpect(jsonPath("$.message.id").value(first + 1));

        assertThat(orderService.calls()).hasSize(1);
        assertThat(messages()).isEqualTo(2);
    }

    /**
     * The merchant replies on its thread with no call; its answer shows the
     * buyer's account id (never an email), the buyer's never does. Mutation:
     * buyerAccountId shown to the buyer too.
     */
    @Test
    void theMerchantRepliesAndSeesTheBuyersAccount() throws Exception {
        givenAThreadOpenedByTheBuyer();

        send(MERCHANT_JWT, body("Thanks"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.message.senderType").value("MERCHANT"))
                .andExpect(jsonPath("$.thread.buyerAccountId").value(12))
                .andExpect(jsonPath("$.thread.messageCount").value(2));
        send(BUYER_JWT, body("Welcome"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.thread.buyerAccountId").doesNotExist());

        assertThat(orderService.calls()).hasSize(1);
        assertThat(jdbc.queryForList("SELECT sender_type FROM message ORDER BY id", String.class))
                .containsExactly("BUYER", "MERCHANT", "BUYER");
    }

    /**
     * A merchant never opens a thread: 404 THREAD_NOT_FOUND, no call, nothing
     * stored. Mutation: the merchant treated as a buyer when there is no
     * thread.
     */
    @Test
    void aMerchantNeverOpensAThread() throws Exception {
        givenTheOrder();

        send(MERCHANT_JWT, body("Hello"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("THREAD_NOT_FOUND"));

        assertThat(orderService.calls()).isEmpty();
        assertThat(threads()).isZero();
    }

    /**
     * A buyer's message on a RESOLVED thread reopens it; a merchant's leaves it
     * RESOLVED, its resolvedAt kept. Mutations: no reopen; the merchant's
     * message reopening it too.
     */
    @Test
    void aBuyerReopensAResolvedThreadAndAMerchantDoesNot() throws Exception {
        givenAThreadOpenedByTheBuyer();
        resolve();

        send(MERCHANT_JWT, body("Anything else?"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.thread.status").value("RESOLVED"))
                .andExpect(jsonPath("$.thread.resolvedAt").value("2027-03-01T10:00:00.123456Z"));
        send(BUYER_JWT, body("Yes, one more thing"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.thread.status").value("OPEN"))
                .andExpect(jsonPath("$.thread.resolvedAt").doesNotExist());

        assertThat(thread()).containsEntry("status", "OPEN").containsEntry("resolved_at", null)
                .containsEntry("message_count", 3);
    }

    /**
     * Another buyer, on an order whose thread exists, gets the order's 404,
     * with no call and nothing stored: the same answer as for an order that is
     * not theirs. Mutation: the buyer comparison removed (the message is
     * added to someone else's thread).
     */
    @Test
    void anotherBuyerGetsOrderNotFound() throws Exception {
        givenAThreadOpenedByTheBuyer();

        send(TestTokens.buyer(99), body("Hi"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("There is no such order."));

        assertThat(orderService.calls()).hasSize(1);
        assertThat(messages()).isEqualTo(1);
    }

    /**
     * order-service's answers on opening, nothing stored in any: its 404 is
     * ORDER_NOT_FOUND, an order without the merchant MERCHANT_NOT_IN_ORDER,
     * its 401 a 401, a 503 or an answer that cannot be read 503
     * ORDER_UNAVAILABLE. Mutations: the merchant check removed; order-service's
     * 401 not mapped to a 401 (a 500).
     */
    @Test
    void orderServicesAnswersOnOpening() throws Exception {
        send(BUYER_JWT, body("Hi")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("There is no such order."));
        orderService.givenOrder(REFERENCE, BUYER, OTHER_MERCHANT);
        send(BUYER_JWT, body("Hi")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MERCHANT_NOT_IN_ORDER"));
        orderService.answer(401, "");
        send(BUYER_JWT, body("Hi")).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer error=\"invalid_token\""));
        for (String answer : List.of("503|{}", "500|{}", "200|nonsense", "200|{\"reference\":\"" + REFERENCE + "\"}")) {
            int bar = answer.indexOf('|');
            orderService.answer(Integer.parseInt(answer.substring(0, bar)), answer.substring(bar + 1));
            send(BUYER_JWT, body("Hi")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("ORDER_UNAVAILABLE"));
        }

        assertThat(threads()).isZero();
        assertThat(messages()).isZero();
    }

    /**
     * A thread holds 500 messages: the 500th is stored, the 501st is 409
     * THREAD_FULL from anyone, and nothing changes, not even a RESOLVED
     * thread's status. Mutation: the limit not checked before adding (the
     * entity's own guard throws: a 500).
     */
    @Test
    void aThreadHoldsAtMost500Messages() throws Exception {
        givenAThreadOpenedByTheBuyer();
        jdbc.update("UPDATE thread SET message_count = 499");

        send(BUYER_JWT, body("The 500th")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.thread.messageCount").value(500));
        resolve();
        for (String token : List.of(BUYER_JWT, MERCHANT_JWT)) {
            send(token, body("One too many"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("THREAD_FULL"))
                    .andExpect(jsonPath("$.detail").value("The thread has 500 messages."));
        }

        assertThat(thread()).containsEntry("message_count", 500).containsEntry("status", "RESOLVED");
        assertThat(messages()).isEqualTo(2);
    }

    /**
     * The caller is the merchant only when its merchantId claim is the
     * path's: a merchant account writing to another merchant's thread is a
     * buyer, so order-service decides (its sub 30 placed no order: 404); a
     * merchant account that placed the order opens the thread as its buyer.
     */
    @Test
    void aMerchantTokenForAnotherMerchantIsABuyer() throws Exception {
        givenTheOrder();

        send(TestTokens.merchant(MERCHANT_ACCOUNT, OTHER_MERCHANT), body("Hi"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        send(TestTokens.merchant(BUYER, OTHER_MERCHANT), body("Hi"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.message.senderType").value("BUYER"))
                .andExpect(jsonPath("$.thread.buyerAccountId").doesNotExist());
    }
}
