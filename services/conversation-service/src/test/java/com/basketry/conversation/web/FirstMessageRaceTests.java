package com.basketry.conversation.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.WebTestBase;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A buyer's first message sent from two tabs at once (DESIGN.md Section 3,
 * conversation-service): both are stored, in one thread, and both answers are
 * 201. Deterministic: the fake order-service holds each request at a barrier
 * until both have arrived, so both have already found no thread and both try
 * to insert it; the unique constraint lets one in. On H2 and on PostgreSQL
 * (where the losing transaction is aborted). Every wait is at most 30 s and
 * fails saying why.
 */
class FirstMessageRaceTests extends WebTestBase {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Mutation: the unique violation not caught (the second tab's answer is a
     * 500 and its message is lost).
     */
    @Test
    void twoFirstMessagesAtOnceAreBothStoredInOneThread() throws Exception {
        givenTheOrder();
        CyclicBarrier bothAtOrderService = new CyclicBarrier(2);
        List<String> failures = new CopyOnWriteArrayList<>();
        orderService.whileAnswering(path -> {
            try {
                bothAtOrderService.await(30, TimeUnit.SECONDS);
            } catch (TimeoutException | BrokenBarrierException notBoth) {
                failures.add("the two first messages did not both reach order-service within 30 s");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                failures.add("interrupted while waiting for the second first message");
            }
        });

        CompletableFuture<MockHttpServletResponse> first = CompletableFuture.supplyAsync(() -> sent("From tab 1"));
        CompletableFuture<MockHttpServletResponse> second = CompletableFuture.supplyAsync(() -> sent("From tab 2"));
        MockHttpServletResponse one = finished(first, "tab 1");
        MockHttpServletResponse two = finished(second, "tab 2");

        assertThat(failures).isEmpty();
        assertThat(List.of(one.getStatus(), two.getStatus())).containsExactly(201, 201);
        JsonNode a = JSON.readTree(one.getContentAsString());
        JsonNode b = JSON.readTree(two.getContentAsString());
        assertThat(List.of(a.at("/thread/messageCount").intValue(), b.at("/thread/messageCount").intValue()))
                .containsExactlyInAnyOrder(1, 2);
        assertThat(a.at("/message/id").longValue()).isNotEqualTo(b.at("/message/id").longValue());
        assertThat(threads()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT message_count FROM thread", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT body FROM message ORDER BY body", String.class))
                .containsExactly("From tab 1", "From tab 2");
        assertThat(orderService.calls()).hasSize(2);
    }

    private MockHttpServletResponse sent(String text) {
        try {
            return send(BUYER_JWT, body(text)).andReturn().getResponse();
        } catch (Exception failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static MockHttpServletResponse finished(CompletableFuture<MockHttpServletResponse> request, String which)
            throws Exception {
        try {
            return request.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException late) {
            throw new AssertionError("the first message from " + which + " did not finish within 30 s");
        }
    }
}
