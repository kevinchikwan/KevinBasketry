package com.basketry.conversation.support;

import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Every Spring test of conversation-service: the real application on the test
 * database (H2, or PostgreSQL in postgresTest), emptied before each test, with
 * identity-service's JWKS and order-service played by {@link FakeOrderService}
 * over real HTTP, and a clock the test moves.
 */
@SpringBootTest
@Import(ConversationServiceTestBase.TestClock.class)
public abstract class ConversationServiceTestBase {

    /** With nanoseconds, so a test sees that the stored times are truncated to microseconds. */
    public static final Instant T0 = Instant.parse("2027-03-01T10:00:00.123456789Z");

    @DynamicPropertySource
    static void downstreamServices(DynamicPropertyRegistry registry) {
        registry.add("basketry.identity.base-url", () -> FakeOrderService.shared().baseUrl());
        registry.add("basketry.order.base-url", () -> FakeOrderService.shared().baseUrl());
    }

    @TestConfiguration
    public static class TestClock {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(T0);
        }
    }

    protected final FakeOrderService orderService = FakeOrderService.shared();

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected MutableClock clock;

    @BeforeEach
    void emptyTheDatabaseAndTheServices() {
        // Messages first: each references its thread.
        jdbc.update("DELETE FROM message");
        jdbc.update("DELETE FROM thread");
        orderService.reset();
        clock.set(T0);
    }
}
