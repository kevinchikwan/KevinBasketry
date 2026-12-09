package com.basketry.conversation.schema;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.conversation.support.ConversationServiceTestBase;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The indexes DESIGN.md lists (Section 2, conversation-service), read through
 * JDBC's metadata, so the same test runs on H2 and on PostgreSQL. Compared by
 * their columns in order, not by name: the column order is what the reads need.
 */
class SchemaIndexTests extends ConversationServiceTestBase {

    @Autowired
    private DataSource dataSource;

    /**
     * Mutations: ix_thread_merchant_status dropped; its columns swapped
     * (status, merchant_id); ix_thread_merchant_last_message dropped;
     * ix_thread_buyer_last_message dropped.
     */
    @Test
    void theThreadIndexes() throws SQLException {
        assertThat(indexes("thread").values()).contains(
                List.of("merchant_id", "status"),
                List.of("merchant_id", "last_message_at"),
                List.of("buyer_account_id", "last_message_at"),
                List.of("order_reference", "merchant_id"));
    }

    /** Mutation: ix_message_thread_id dropped (only the foreign key's own index, if any, is left). */
    @Test
    void theMessageIndex() throws SQLException {
        assertThat(indexes("message").values()).contains(List.of("thread_id", "id"));
    }

    /** Index name to its columns, in order. */
    private Map<String, List<String>> indexes(String table) throws SQLException {
        Map<String, List<String>> indexes = new TreeMap<>();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            try (ResultSet rows = metaData.getIndexInfo(null, null, table, false, false)) {
                while (rows.next()) {
                    String column = rows.getString("COLUMN_NAME");
                    if (column == null) {
                        continue; // a table statistic row, not a column
                    }
                    List<String> columns = indexes.computeIfAbsent(rows.getString("INDEX_NAME"),
                            name -> new ArrayList<>());
                    int position = rows.getInt("ORDINAL_POSITION");
                    while (columns.size() < position) {
                        columns.add(null);
                    }
                    columns.set(position - 1, column.toLowerCase());
                }
            }
        }
        return indexes;
    }
}
