package com.basketry.promotion.usage;

import static com.basketry.promotion.support.TopicReader.PATIENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.basketry.promotion.coupon.Coupon;
import com.basketry.promotion.coupon.CouponCode;
import com.basketry.promotion.coupon.CouponRepository;
import com.basketry.promotion.coupon.CouponScope;
import com.basketry.promotion.coupon.Discount;
import com.basketry.promotion.coupon.DiscountType;
import com.basketry.promotion.support.LogLevelsRestored;
import com.basketry.promotion.support.LogLine;
import com.basketry.promotion.support.PromotionServiceTestBase;
import com.basketry.promotion.support.TopicReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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
 * The order.succeeded listener with the ROOT logger at TRACE, so every logger
 * nobody has listed logs at its most detailed (DESIGN.md Section 5,
 * promotion-service): the coupon code of an event is in no log line, and no
 * line prints the listener's record. The record itself is checked too, because
 * its key and value are byte arrays here: a printed one shows [B@ and a hash,
 * so a check on the code alone would pass with the record in the log.
 *
 * <p>Not turned up, because they print whole records and no setting of ours can
 * stop them: the Kafka client (org.apache.kafka, and the embedded broker's
 * kafka.*) and Spring's DefaultKafkaProducerFactory. Testcontainers' loggers
 * stay at INFO too. Every level is put back afterwards (LogLevelsRestored). Its
 * own context (basketry.test.context).
 */
@ExtendWith(OutputCaptureExtension.class)
@EmbeddedKafka(
        topics = OrderSucceededTopic.NAME,
        partitions = 3,
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@TestPropertySource(properties = {
        "basketry.coupon-usage.consumer.enabled=true",
        "logging.level.root=TRACE",
        "logging.level.org.apache.kafka=INFO",
        "logging.level.kafka=INFO",
        "logging.level.state.change.logger=INFO",
        "logging.level.org.springframework.kafka.core.DefaultKafkaProducerFactory=DEBUG",
        "logging.level.org.testcontainers=INFO",
        "logging.level.com.github.dockerjava=INFO",
        "logging.level.tc=INFO",
        "basketry.test.context=order-succeeded-root-trace"})
class OrderSucceededAtRootTraceTests extends PromotionServiceTestBase {

    /** Every other logger the properties above set. */
    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.apache.kafka", "kafka", "state.change.logger",
            "org.springframework.kafka.core.DefaultKafkaProducerFactory", "org.testcontainers",
            "com.github.dockerjava", "tc");

    private static final String SENTINEL = "TRACED7Q2Z";
    /** The code of a coupon that exists, and of one that does not. */
    private static final String COUNTED_CODE = SENTINEL + "A";
    private static final String MISSING_CODE = SENTINEL + "B";

    @Autowired
    private KafkaTemplate<byte[], byte[]> kafka;

    @Autowired
    private EmbeddedKafkaBroker broker;

    @Autowired
    private CouponRepository coupons;

    /**
     * A counted event, one whose coupon does not exist, and a malformed one
     * (its code is not normalised) that is dead-lettered. Mutation:
     * application.yml's org.springframework.messaging.handler.HandlerMethod
     * line removed (every listener call's arguments, the whole record).
     */
    @Test
    void noLoggerAtTracePrintsTheRecordOrItsCouponCode(CapturedOutput output) throws Exception {
        coupons.save(new Coupon(new CouponCode(COUNTED_CODE), CouponScope.PLATFORM, null,
                new Discount(DiscountType.FIXED, new BigDecimal("5.00")), CouponUsageServiceTests.FAR_FUTURE));
        int from = output.getAll().length();

        send(401, COUNTED_CODE);
        send(402, MISSING_CODE);
        send(403, COUNTED_CODE.toLowerCase(Locale.ROOT));

        await().atMost(PATIENCE).until(() -> {
            String logged = output.getAll().substring(from);
            return logged.contains("(orderId 401) counted for coupon") && logged.contains("(orderId 402) carries");
        });
        TopicReader.readKey(broker, OrderSucceededKafkaTests.DLT, OrderSucceededKafkaTests.key(403), 1);

        String logged = output.getAll().substring(from);
        assertTheListenerWasCapturedAtTrace(logged);
        String asNumbers = Arrays.toString(SENTINEL.getBytes(StandardCharsets.UTF_8)).replaceAll("[\\[\\]]", "");
        List<String> leaks = logged.lines()
                .filter(line -> line.toUpperCase(Locale.ROOT).contains(SENTINEL) || line.contains(asNumbers)
                        || line.contains("ConsumerRecord(")).toList();
        assertThat(leaks).as("lines that print the listener's record or a coupon code").isEmpty();
    }

    private void send(long orderId, String code) throws Exception {
        kafka.send(OrderSucceededTopic.NAME, OrderSucceededKafkaTests.key(orderId),
                OrderSucceededKafkaTests.event(orderId, code).getBytes(StandardCharsets.UTF_8)).get();
    }

    /**
     * Without this the check after it would pass on an empty capture, or on
     * one at INFO. Only the lines since the first send count.
     */
    private static void assertTheListenerWasCapturedAtTrace(String logged) {
        assertThat(logged).contains("Sending record " + OrderSucceededTopic.NAME + "-");
        List<LogLine> lines = LogLine.in(logged);
        assertThat(lines).as("TRACE lines of Spring Kafka's listener container")
                .anyMatch(line -> line.level().equals("TRACE") && line.isUnder("org.springframework.kafka.listener"));
        LogLine.assertEachLogged(lines, "org.hibernate.SQL", "com.basketry.promotion.usage");
    }
}
