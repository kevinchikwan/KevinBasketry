package com.basketry.order.results;

import static com.basketry.order.support.TopicReader.PATIENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.basketry.order.order.ChargeStatus;
import com.basketry.order.order.OrderStatus;
import com.basketry.order.saga.SagaResult;
import com.basketry.order.saga.SagaService;
import com.basketry.order.support.SagaTestBase;
import com.basketry.order.support.TopicReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.clients.admin.GroupListing;
import org.apache.kafka.clients.admin.MemberDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The six result listeners against a real broker (embedded, so no Docker),
 * which, like the Compose broker, creates no topic by itself: the result topics
 * are created here as payment-service and inventory-service would, the
 * dead-letter topics by order-service (DESIGN.md Section 5, order-service
 * results).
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
        "basketry.order-results.retry-initial=5ms",
        "basketry.order-results.retry-max=20ms"})
class ResultListenerKafkaTests extends SagaTestBase {

    /** The ERROR line only a charged result's dead letter gets. */
    private static final String CHARGED_LINE = "was not applied: a customer may have been charged, and nothing"
            + " refunds it until its dead letter in order.merchant.charged.order-service.DLT is replayed";

    /** The CHECK of the refusal tests refuses exactly this reference, which no other test uses. */
    private static final String REFUSED_REF = "TXN-" + "e".repeat(32);

    /** Written out, not built by ResultTopics, so a wrong suffix there is caught. */
    private static final String DLT = "order.merchant.charged.order-service.DLT";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private EmbeddedKafkaBroker broker;

    @MockitoSpyBean
    private SagaService spiedSaga;

    /**
     * The parser has no proxy and runs on the listener's thread just before the
     * hand-over, so it sees the listener's own state; SagaService's spy sits
     * inside its transactional proxy and would always see its own transaction.
     */
    @MockitoSpyBean
    private ResultParser spiedParser;

    /** For every result the listeners parsed: whether a transaction was open at that moment. */
    private final List<Boolean> transactionOpenInTheListener = new CopyOnWriteArrayList<>();

    @BeforeEach
    void recordTheListenersState() {
        transactionOpenInTheListener.clear();
        doAnswer(invocation -> {
            transactionOpenInTheListener.add(TransactionSynchronizationManager.isActualTransactionActive());
            return invocation.callRealMethod();
        }).when(spiedParser).parse(any(), any());
    }

    private void send(String topic, long orderId, String value) throws Exception {
        kafka.send(topic, Long.toString(orderId), value).get();
    }

    private static String chargedJson(long orderId, long merchantId) {
        return "{\"schemaVersion\":1,\"orderId\":" + orderId + ",\"merchantId\":" + merchantId
                + ",\"transactionRef\":\"" + ref(merchantId) + "\"}";
    }

    private static String lineJson(long orderId, long productId) {
        return "{\"schemaVersion\":1,\"orderId\":" + orderId + ",\"productId\":" + productId + "}";
    }

    /**
     * Results on the topics drive the order to SUCCEEDED, and no listener hands
     * a result over inside a transaction. Mutations: the reserved listener
     * subscribed to order.stock.released (reservations never read);
     * {@code @Transactional} on the listener's handle method.
     */
    @Test
    void resultsOnTheTopicsDriveTheOrder() throws Exception {
        long id = order();

        send(ResultTopics.CHARGED, id, chargedJson(id, MERCHANT));
        send(ResultTopics.CHARGED, id, chargedJson(id, OTHER_MERCHANT));
        send(ResultTopics.RESERVED, id, lineJson(id, PRODUCT_A));
        send(ResultTopics.RESERVED, id, lineJson(id, PRODUCT_B));

        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.SUCCEEDED));
        assertThat(transactionOpenInTheListener).hasSize(4).containsOnly(false);
    }

    /**
     * A malformed result goes to order-service's own dead-letter topic, byte
     * for byte, keyed like the original, with only our two exception headers;
     * the next record of the partition is still applied. Mutations: Spring's
     * default exception headers (a stack trace header appears); the
     * dead-letter topic without ".order-service". A malformed charged result
     * is money taken too, so it gets the charged line. Mutation: that line only
     * for a refused row.
     */
    @Test
    void aMalformedResultIsDeadLetteredAndTheNextOneApplied(CapturedOutput output) throws Exception {
        long id = order();
        int from = output.getAll().length();
        String malformed = "{\"schemaVersion\":1,\"orderId\":" + id + ",\"merchantId\":3,\"transactionRef\":\"nope\"}";

        send(ResultTopics.CHARGED, id, malformed);
        send(ResultTopics.CHARGED, id, chargedJson(id, MERCHANT));

        ConsumerRecord<String, String> deadLetter = TopicReader.readKey(broker, DLT, Long.toString(id), 1).getFirst();
        assertThat(deadLetter.value()).isEqualTo(malformed);
        List<String> headers = new ArrayList<>();
        for (Header header : deadLetter.headers()) {
            headers.add(header.key() + "=" + new String(header.value(), StandardCharsets.UTF_8));
        }
        assertThat(headers).contains(
                "kafka_dlt-exception-fqcn=" + InvalidResultException.class.getName(),
                "kafka_dlt-exception-message=transactionRef must be TXN- and 32 lowercase hex digits");
        assertThat(headers).noneMatch(header -> header.startsWith("kafka_dlt-exception-stacktrace")
                || header.startsWith("kafka_dlt-exception-cause-fqcn"));
        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.CHARGED));
        assertThat(chargedLines(output, from)).hasSize(1);
    }

    /**
     * A reasonCode with a NUL can never be stored on PostgreSQL: the parser
     * refuses it, so it is dead-lettered at once (one attempt, no wait) and the
     * next result of the partition is applied. No money was taken, so there is
     * no charged line. Mutations: the parser's NUL check removed (on H2 the code
     * is stored, on PostgreSQL 5 attempts); the charged line for every topic.
     */
    @Test
    void aReasonCodeWithANulIsDeadLetteredAtOnce(CapturedOutput output) throws Exception {
        long id = order();
        String declined = "{\"schemaVersion\":1,\"orderId\":" + id + ",\"merchantId\":%d,\"reasonCode\":\"%s\"}";
        String withNul = declined.formatted(MERCHANT, "5\\" + "u00001");
        int from = output.getAll().length();

        send(ResultTopics.DECLINED, id, withNul);
        send(ResultTopics.DECLINED, id, declined.formatted(OTHER_MERCHANT, "51"));

        ConsumerRecord<String, String> deadLetter = TopicReader.readKey(broker,
                "order.merchant.declined.order-service.DLT", Long.toString(id), 1).getFirst();
        assertThat(deadLetter.value()).isEqualTo(withNul);
        assertThat(header(deadLetter, "kafka_dlt-exception-message"))
                .isEqualTo("reasonCode must not contain a NUL character");
        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(chargeOf(id, OTHER_MERCHANT).getStatus()).isEqualTo(ChargeStatus.DECLINED));
        assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.REQUESTED);
        verify(spiedParser, times(1)).parse(ResultTopics.DECLINED, withNul);
        assertThat(chargedLines(output, from)).isEmpty();
    }

    /**
     * A row the database refuses (a CHECK added by the test) is tried 5 times
     * and dead-lettered by class only, with the charged line; the result behind
     * it in the partition is applied while the CHECK still stands. A replay
     * after the fix is applied. Mutations: refused rows retried with no limit
     * (the old rule); refused rows dead-lettered at once; the charged line
     * removed.
     */
    @Test
    void aRefusedChargedResultIsDeadLetteredAfterFiveAttemptsAndTheNextIsApplied(CapturedOutput output)
            throws Exception {
        long id = order();
        String refused = chargedJson(id, MERCHANT).replace(ref(MERCHANT), REFUSED_REF);
        int from = output.getAll().length();
        ConsumerRecord<String, String> deadLetter;
        refuseTheReference();
        try {
            send(ResultTopics.CHARGED, id, refused);
            send(ResultTopics.CHARGED, id, chargedJson(id, OTHER_MERCHANT));

            deadLetter = TopicReader.readKey(broker, DLT, Long.toString(id), 1).getFirst();
            await().atMost(PATIENCE).untilAsserted(() ->
                    assertThat(chargeOf(id, OTHER_MERCHANT).getStatus()).isEqualTo(ChargeStatus.CHARGED));
        } finally {
            acceptTheReference();
        }

        verify(spiedParser, times(5)).parse(ResultTopics.CHARGED, refused);
        assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.REQUESTED);
        assertThat(deadLetter.value()).isEqualTo(refused);
        assertThat(header(deadLetter, "kafka_dlt-exception-fqcn"))
                .isEqualTo(DataIntegrityViolationException.class.getName());
        assertThat(header(deadLetter, "kafka_dlt-exception-message")).isEqualTo(ResultConsumerConfig.UNEXPECTED);
        assertThat(output.getAll().substring(from)).contains(" to " + DLT + " after an unexpected error: "
                + DataIntegrityViolationException.class.getName());
        assertThat(chargedLines(output, from)).singleElement().asString().contains("ERROR").contains(CHARGED_LINE);

        send(ResultTopics.CHARGED, id, deadLetter.value());

        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.CHARGED));
    }

    /**
     * Today's gap, stated in DESIGN.md Section 5 and at the top of ROADMAP F: a
     * dead-lettered charged result ends as an order FAILED with no refund and
     * no needsAttention, and only a replay refunds the money. This test changes
     * when the dead letter leaves a trace of its own.
     */
    @Test
    void aDeadLetteredChargedResultIsRefundedOnlyOnceItIsReplayed() throws Exception {
        long id = order();
        reservationFailed(id, PRODUCT_A, "INSUFFICIENT_STOCK");
        reservationFailed(id, PRODUCT_B, "INSUFFICIENT_STOCK");
        String deadLetter;
        refuseTheReference();
        try {
            send(ResultTopics.CHARGED, id, chargedJson(id, MERCHANT).replace(ref(MERCHANT), REFUSED_REF));
            deadLetter = TopicReader.readKey(broker, DLT, Long.toString(id), 1).getFirst().value();
        } finally {
            acceptTheReference();
        }

        passAfter(DEADLINE.plusSeconds(1));

        assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.TIMED_OUT);
        assertThat(orderOf(id).getStatus()).isEqualTo(OrderStatus.FAILED);
        assertThat(orderOf(id).isNeedsAttention()).isFalse();
        assertThat(refunds(id)).isEmpty();

        send(ResultTopics.CHARGED, id, deadLetter);

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(refunds(id)).singleElement()
                .satisfies(row -> assertThat(row.getPayload()).contains(REFUSED_REF)));
        assertThat(chargeOf(id, MERCHANT).getStatus()).isEqualTo(ChargeStatus.REFUND_REQUESTED);
    }

    private void refuseTheReference() {
        jdbc.execute("ALTER TABLE merchant_charge ADD CONSTRAINT ck_test_refused CHECK (transaction_ref <> '"
                + REFUSED_REF + "')");
    }

    private void acceptTheReference() {
        jdbc.execute("ALTER TABLE merchant_charge DROP CONSTRAINT ck_test_refused");
    }

    /** Whatever topic they name: a line for another topic's result must not go unseen. */
    private static List<String> chargedLines(CapturedOutput output, int from) {
        return output.getAll().substring(from).lines().filter(line -> line.contains("Charged result ")).toList();
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    /**
     * An unexpected error is dead-lettered with our own message, and the log
     * line names its class only (F0): the exception's message is not ours to
     * quote. Mutations: the exception's own message in the header; the log line
     * given the exception again (its message and stack trace).
     */
    @Test
    void anUnexpectedErrorIsDeadLetteredAndLoggedByClassOnly(CapturedOutput output) throws Exception {
        long id = order();
        doThrow(new IllegalStateException("bugsentinel7q")).when(spiedSaga)
                .apply(argThat(result -> result instanceof SagaResult.Charged));
        int from = output.getAll().length();

        send(ResultTopics.CHARGED, id, chargedJson(id, MERCHANT));

        ConsumerRecord<String, String> deadLetter = TopicReader.readKey(broker, DLT, Long.toString(id), 1).getFirst();
        assertThat(new String(deadLetter.headers().lastHeader("kafka_dlt-exception-message").value(),
                StandardCharsets.UTF_8)).isEqualTo("Unexpected error; see the order-service log for this record");
        assertThat(output.getAll().substring(from))
                .contains(" to " + DLT + " after an unexpected error: java.lang.IllegalStateException")
                .doesNotContain("bugsentinel7q");
    }

    /**
     * The six listeners form one consumer group, order-service (the
     * spring.kafka.consumer.group-id), as payment-service's and
     * inventory-service's do, and between them hold every partition of the six
     * result topics. TopicReader's own groups ("test-...") are left out.
     * Mutation: one listener without idIsGroup = false (it forms its own group,
     * named after its id).
     */
    @Test
    void theSixListenersFormOneConsumerGroup() {
        try (Admin admin = Admin.create(Map.<String, Object>of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString()))) {
            await().atMost(PATIENCE).untilAsserted(() -> {
                List<String> groups = admin.listGroups().all().get().stream()
                        .map(GroupListing::groupId)
                        .filter(group -> !group.startsWith("test-"))
                        .sorted()
                        .toList();
                assertThat(groups).containsExactly("order-service");
                ConsumerGroupDescription group = admin.describeConsumerGroups(List.of("order-service"))
                        .all().get().get("order-service");
                assertThat(group.members()).hasSize(6);
                Set<String> assigned = new TreeSet<>();
                long partitions = 0;
                for (MemberDescription member : group.members()) {
                    for (TopicPartition partition : member.assignment().topicPartitions()) {
                        assigned.add(partition.topic());
                        partitions++;
                    }
                }
                assertThat(assigned).containsExactlyInAnyOrder(ResultTopics.CHARGED, ResultTopics.DECLINED,
                        ResultTopics.REFUNDED, ResultTopics.RESERVED, ResultTopics.RESERVATION_FAILED,
                        ResultTopics.RELEASED);
                assertThat(partitions).isEqualTo(18);
            });
        }
    }

    /**
     * A database failure is retried, never dead-lettered: the result is applied
     * once the database answers. Mutation: isDatabaseFailure always false (the
     * result goes to the dead-letter topic and is lost to the order).
     */
    @Test
    void aDatabaseFailureIsRetriedNotDeadLettered() throws Exception {
        long id = order();
        AtomicInteger failures = new AtomicInteger();
        doAnswer(invocation -> {
            if (failures.incrementAndGet() <= 2) {
                throw new DataAccessResourceFailureException("database down");
            }
            return invocation.callRealMethod();
        }).when(spiedSaga).apply(argThat(result -> result instanceof SagaResult.Reserved));

        send(ResultTopics.RESERVED, id, lineJson(id, PRODUCT_A));

        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(lineOf(id, PRODUCT_A).getStatus()).isEqualTo(com.basketry.order.order.LineStatus.RESERVED));
        assertThat(failures.get()).isEqualTo(3);
    }

    /**
     * The limit counts refusals only: an outage before them uses none of the 5
     * attempts, so a result is never given up because the database was down.
     * Mutation: one limit for every database failure (dead-lettered during the
     * outage).
     */
    @Test
    void anOutageUsesNoneOfARefusedRowsAttempts() throws Exception {
        long id = order();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() <= 15) {
                throw new DataAccessResourceFailureException("database down");
            }
            throw new DataIntegrityViolationException("refused");
        }).when(spiedSaga).apply(argThat(result -> result instanceof SagaResult.Released));

        send(ResultTopics.RELEASED, id, lineJson(id, PRODUCT_A));

        assertThat(header(TopicReader.readKey(broker, "order.stock.released.order-service.DLT", Long.toString(id), 1)
                .getFirst(), "kafka_dlt-exception-fqcn")).isEqualTo(DataIntegrityViolationException.class.getName());
        assertThat(calls).hasValue(20);
    }
}
