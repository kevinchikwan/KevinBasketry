package com.basketry.order.results;

import static com.basketry.order.support.TopicReader.PATIENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.basketry.order.order.ChargeStatus;
import com.basketry.order.support.LogLevelsRestored;
import com.basketry.order.support.LogLine;
import com.basketry.order.support.SagaTestBase;
import com.basketry.order.support.TopicReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

/**
 * The result listeners with the ROOT logger at TRACE, so every logger nobody
 * has listed logs at its most detailed (DESIGN.md Section 5, order-service
 * results): no line prints the listener's record or its transactionRef.
 *
 * <p>Not turned up, because they print whole records and no setting of ours can
 * stop them: the Kafka client (org.apache.kafka, and the embedded broker's
 * kafka.*) and Spring's DefaultKafkaProducerFactory. Testcontainers' loggers
 * stay at INFO too. Every level is put back afterwards (LogLevelsRestored). Its
 * own context (basketry.test.context).
 */
@ExtendWith(OutputCaptureExtension.class)
@EmbeddedKafka(
        topics = {ResultTopics.CHARGED, ResultTopics.DECLINED, ResultTopics.REFUNDED, ResultTopics.RESERVED,
                ResultTopics.RESERVATION_FAILED, ResultTopics.RELEASED},
        partitions = 3,
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@TestPropertySource(properties = {
        "basketry.order-results.consumer.enabled=true",
        "basketry.order-results.retry-initial=50ms",
        "basketry.order-results.retry-max=200ms",
        "logging.level.root=TRACE",
        "logging.level.org.apache.kafka=INFO",
        "logging.level.kafka=INFO",
        "logging.level.state.change.logger=INFO",
        "logging.level.org.springframework.kafka.core.DefaultKafkaProducerFactory=DEBUG",
        "logging.level.org.testcontainers=INFO",
        "logging.level.com.github.dockerjava=INFO",
        "logging.level.tc=INFO",
        "basketry.test.context=result-root-trace"})
class ResultAtRootTraceTests extends SagaTestBase {

    /** Every other logger the properties above set. */
    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.apache.kafka", "kafka", "state.change.logger",
            "org.springframework.kafka.core.DefaultKafkaProducerFactory", "org.testcontainers",
            "com.github.dockerjava", "tc");

    private static final String SENTINEL = "7c3e51f0a9b2";
    private static final String TRANSACTION_REF = "TXN-" + SENTINEL + "4d68c1f7e2a05b9d3846";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private EmbeddedKafkaBroker broker;

    /**
     * A charge result that is applied, and a malformed one (its transactionRef
     * is too long) that is dead-lettered. Mutation: application.yml's
     * org.springframework.messaging.handler.HandlerMethod line removed (every
     * listener call's arguments, the whole record).
     */
    @Test
    void noLoggerAtTracePrintsTheRecordOrItsTransactionRef(CapturedOutput output) throws Exception {
        long id = order();
        int from = output.getAll().length();

        send(id, TRANSACTION_REF + "0");
        send(id, TRANSACTION_REF);

        TopicReader.readKey(broker, ResultTopics.deadLetterTopicOf(ResultTopics.CHARGED), Long.toString(id), 1);
        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.CHARGED));
        assertThat(chargeOf(id, MERCHANT).getTransactionRef()).isEqualTo(TRANSACTION_REF);

        String logged = output.getAll().substring(from);
        assertTheListenerWasCapturedAtTrace(logged);
        List<String> leaks = logged.lines()
                .filter(line -> line.contains(SENTINEL) || line.contains("ConsumerRecord(")).toList();
        assertThat(leaks).as("lines that print the listener's record or its transactionRef").isEmpty();
    }

    /**
     * A charge result whose row the database refuses, at each of its 5 attempts
     * and up to its dead letter: PostgreSQL's error text quotes the row, the
     * transactionRef included (H2's does not). The dead letter's lines name the
     * class only. Mutations, both on PostgreSQL: ResultConsumerConfig's
     * dead-letter line given the exception; application.yml's
     * org.hibernate.orm.jdbc.error line removed.
     */
    @Test
    void noLoggerAtTracePrintsARefusedResultsRow(CapturedOutput output) throws Exception {
        long id = order();
        jdbc.execute("ALTER TABLE merchant_charge ADD CONSTRAINT ck_test_refused CHECK (transaction_ref NOT LIKE '%"
                + SENTINEL + "%')");
        String logged;
        try {
            int from = output.getAll().length();

            send(id, TRANSACTION_REF);

            TopicReader.readKey(broker, ResultTopics.deadLetterTopicOf(ResultTopics.CHARGED), Long.toString(id), 1);
            await().atMost(PATIENCE).until(() -> output.getAll().substring(from).contains(" was not applied: "));
            logged = output.getAll().substring(from);
        } finally {
            jdbc.execute("ALTER TABLE merchant_charge DROP CONSTRAINT ck_test_refused");
        }

        assertTheListenerWasCapturedAtTrace(logged);
        assertThat(logged).contains("Record in retry and not yet recovered")
                .contains(" after an unexpected error: org.springframework.dao.DataIntegrityViolationException");
        List<String> leaks = logged.lines().filter(line -> line.contains(SENTINEL) || line.contains("ConsumerRecord(")
                || line.contains("Failing row contains")).toList();
        assertThat(leaks).as("lines that print the refused row, the record or its transactionRef").isEmpty();
    }

    private void send(long orderId, String transactionRef) throws Exception {
        kafka.send(ResultTopics.CHARGED, Long.toString(orderId), "{\"schemaVersion\":1,\"orderId\":" + orderId
                + ",\"merchantId\":" + MERCHANT + ",\"transactionRef\":\"" + transactionRef + "\"}").get();
    }

    /**
     * Without this the check after it would pass on an empty capture, or on
     * one at INFO. Only the lines since the first send count.
     */
    private static void assertTheListenerWasCapturedAtTrace(String logged) {
        assertThat(logged).contains("Sending record " + ResultTopics.CHARGED + "-");
        List<LogLine> lines = LogLine.in(logged);
        assertThat(lines).as("TRACE lines of Spring Kafka's listener container")
                .anyMatch(line -> line.level().equals("TRACE") && line.isUnder("org.springframework.kafka.listener"));
        LogLine.assertEachLogged(lines, "org.hibernate.SQL", "com.basketry.order.results");
    }
}
