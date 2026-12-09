package com.basketry.conversation.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Every Spring test of conversation-service: the real application on the test
 * database (H2, or PostgreSQL in postgresTest), emptied before each test.
 */
@SpringBootTest
public abstract class ConversationServiceTestBase {

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void emptyTheDatabase() {
        // Messages first: each references its thread.
        jdbc.update("DELETE FROM message");
        jdbc.update("DELETE FROM thread");
    }
}
