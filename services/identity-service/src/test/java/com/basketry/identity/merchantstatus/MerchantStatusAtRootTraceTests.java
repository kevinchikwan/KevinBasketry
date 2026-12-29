package com.basketry.identity.merchantstatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.basketry.identity.account.AccountRegistrationService;
import com.basketry.identity.merchantlink.MerchantLinkService;
import com.basketry.identity.support.LogLevelsRestored;
import com.basketry.identity.support.LogLine;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;

/**
 * The merchant.status.changed listener with the ROOT logger at TRACE, so every
 * logger nobody has listed logs at its most detailed (DESIGN.md Section 5, the
 * identity-service consumer): no line prints a record or an email in it, and no
 * dead-letter header quotes it. A real event holds no email; a malformed one
 * can hold anything.
 *
 * <p>Not turned up, because they print whole records and no setting of ours can
 * stop them: the Kafka client (org.apache.kafka, and the embedded broker's
 * kafka.*) and Spring's DefaultKafkaProducerFactory. Testcontainers' loggers
 * stay at INFO too. Every level is put back afterwards (LogLevelsRestored). Its
 * own context (basketry.test.context).
 */
@ExtendWith(OutputCaptureExtension.class)
@EmbeddedKafka(
        topics = MerchantStatusKafkaTests.TOPIC,
        partitions = 3,
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@SpringBootTest(properties = {
        "basketry.merchant-status.consumer.enabled=true",
        "logging.level.root=TRACE",
        "logging.level.org.apache.kafka=INFO",
        "logging.level.kafka=INFO",
        "logging.level.state.change.logger=INFO",
        "logging.level.org.springframework.kafka.core.DefaultKafkaProducerFactory=DEBUG",
        "logging.level.org.testcontainers=INFO",
        "logging.level.com.github.dockerjava=INFO",
        "logging.level.tc=INFO",
        "basketry.test.context=merchant-status-root-trace"})
class MerchantStatusAtRootTraceTests {

    /** Every other logger the properties above set. */
    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.apache.kafka", "kafka", "state.change.logger",
            "org.springframework.kafka.core.DefaultKafkaProducerFactory", "org.testcontainers",
            "com.github.dockerjava", "tc");

    private static final Duration PATIENCE = Duration.ofSeconds(30);
    private static final String DLT = "merchant.status.changed.DLT";
    private static final long MERCHANT = 880_501;
    private static final String SENTINEL = "leaksentinel7q";
    private static final String EMAIL = SENTINEL + "@example.com";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private EmbeddedKafkaBroker broker;

    @Autowired
    private AccountRegistrationService registration;

    @Autowired
    private MerchantLinkService links;

    /**
     * A valid event with the email in an unknown field, which is applied, and
     * three malformed ones, which are dead-lettered: the email as the
     * schemaVersion, as a wrongly typed merchantId (and as the key), and as
     * text that is not JSON. Mutations: application.yml's
     * org.springframework.messaging.handler.HandlerMethod line removed (every
     * listener call's arguments, the whole record); KafkaRecordLogging's
     * producer formatter removed (KafkaTemplate prints the dead letter whole);
     * the schemaVersion quoted in the refusal's message; Jackson's message in
     * it; Spring's default exception headers kept (the stack trace).
     */
    @Test
    void noLoggerAtTraceAndNoDeadLetterHeaderQuotesTheRecord(CapturedOutput output) throws Exception {
        registration.registerBuyer("trace-shop@example.com", "Corr3ct-Horse!");
        links.link("trace-shop@example.com", MERCHANT, null);
        String valid = StatusEvents.event(MERCHANT, false, 1).replace("{\"schemaVersion\"",
                "{\"contact\":\"" + EMAIL + "\",\"schemaVersion\"");
        assertThat(valid).contains(EMAIL);
        List<String> malformed = List.of(
                "{\"schemaVersion\":\"" + EMAIL + "\"}",
                "{\"schemaVersion\":1,\"merchantId\":\"" + EMAIL + "\",\"active\":false,\"version\":1}",
                "{\"schemaVersion\":1,\"merchantId\":" + SENTINEL + "}");
        int from = output.getAll().length();

        send("880501", valid);
        send("880501", malformed.get(0));
        send(EMAIL, malformed.get(1));
        send("880501", malformed.get(2));

        List<ConsumerRecord<String, String>> deadLetters = deadLetters(malformed.size());
        await().atMost(PATIENCE).until(() -> output.getAll().substring(from)
                .contains("Merchant " + MERCHANT + " is now active=false"));

        // The value is kept for repair; only the headers must not quote it.
        assertThat(deadLetters).extracting(ConsumerRecord::value).containsExactlyInAnyOrderElementsOf(malformed);
        assertThat(deadLetters).allSatisfy(MerchantStatusAtRootTraceTests::assertTheHeadersQuoteNothing);
        String logged = output.getAll().substring(from);
        List<String> leaks = logged.lines()
                .filter(line -> line.contains(SENTINEL) || line.contains("ConsumerRecord(")
                        || line.contains("ProducerRecord(")).toList();
        assertThat(leaks).as("lines that print a record or the email in it").isEmpty();
        assertTheListenerWasCapturedAtTrace(logged);
    }

    private void send(String key, String value) throws Exception {
        kafka.send(MerchantStatusKafkaTests.TOPIC, key, value).get();
    }

    /** Only our two exception headers, and the email in none of Spring's others (the original topic, offset, ...). */
    private static void assertTheHeadersQuoteNothing(ConsumerRecord<String, String> deadLetter) {
        List<Header> headers = StreamSupport.stream(deadLetter.headers().spliterator(), false).toList();
        assertThat(headers).extracting(Header::key).filteredOn(name -> name.contains("exception"))
                .containsExactlyInAnyOrder(KafkaHeaders.DLT_EXCEPTION_FQCN, KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        assertThat(text(deadLetter.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_FQCN)))
                .isEqualTo(InvalidMerchantStatusEventException.class.getName());
        assertThat(text(deadLetter.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE)))
                .isIn("schemaVersion is missing or not 1", "The value is not valid JSON, or a field has the wrong type");
        assertThat(headers).allSatisfy(header -> assertThat(text(header)).doesNotContain(SENTINEL));
    }

    private static String text(Header header) {
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private List<ConsumerRecord<String, String>> deadLetters(int expected) {
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-root-trace",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.METADATA_MAX_AGE_CONFIG, 200);
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(DLT));
            await().atMost(PATIENCE).until(() -> {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
                return records.size() >= expected;
            });
        }
        return records;
    }

    /**
     * Without this the leak check would pass on an empty capture, or on one
     * at INFO. Only the lines since the first send count.
     */
    private static void assertTheListenerWasCapturedAtTrace(String logged) {
        assertThat(logged).contains("Sending record " + MerchantStatusKafkaTests.TOPIC + "-")
                // KafkaTemplate's TRACE line of a dead letter, with its place only.
                .contains("Sending: " + DLT + "-");
        List<LogLine> lines = LogLine.in(logged);
        assertThat(lines).as("TRACE lines of Spring Kafka's listener container")
                .anyMatch(line -> line.level().equals("TRACE") && line.isUnder("org.springframework.kafka.listener"));
        LogLine.assertEachLogged(lines, "org.hibernate.SQL", "com.basketry.identity.merchantstatus");
    }
}