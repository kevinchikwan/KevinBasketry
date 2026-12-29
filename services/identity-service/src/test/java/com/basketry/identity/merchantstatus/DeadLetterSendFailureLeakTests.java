package com.basketry.identity.merchantstatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;

/**
 * A dead-letter publish that fails, at the default levels (as
 * payment-service's): Spring Boot's default producer listener,
 * LoggingProducerListener, logs the key and up to 100 characters of the value
 * at ERROR. Measured before KafkaRecordLogging: it printed the email of a
 * malformed record whose email came first. The publish is made to fail with a
 * tiny max.request.size on the service's producer; the record itself is sent by
 * the test's own producer, which has no such limit.
 */
@ExtendWith(OutputCaptureExtension.class)
@EmbeddedKafka(
        topics = MerchantStatusKafkaTests.TOPIC,
        partitions = 3,
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@SpringBootTest(properties = {
        "basketry.merchant-status.consumer.enabled=true",
        "spring.kafka.producer.properties.max.request.size=150",
        // Its own context, so the log is bound to this class's output capture.
        "basketry.test.context=dead-letter-send-failure"})
class DeadLetterSendFailureLeakTests {

    private static final String SENTINEL = "leaksentinel4k";
    private static final String EMAIL = SENTINEL + "@example.com";

    @Autowired
    private EmbeddedKafkaBroker broker;

    /**
     * identity-service's own producer listener logs the topic only. The email
     * is the key too, and the refused schemaVersion. Mutation: the
     * ProducerListener bean removed (Boot's LoggingProducerListener then logs
     * the key and the start of the value).
     */
    @Test
    void aFailedDeadLetterPublishLogsNothingOfTheRecord(CapturedOutput output) throws Exception {
        String malformed = "{\"contact\":\"" + EMAIL + "\",\"schemaVersion\":\"" + EMAIL + "\"}";
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString()),
                new StringSerializer(), new StringSerializer())) {
            producer.send(new ProducerRecord<>(MerchantStatusKafkaTests.TOPIC, EMAIL, malformed)).get();
        }

        // The publish was tried and failed.
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(output).contains("RecordTooLargeException"));

        assertThat(output.getAll()).doesNotContain(SENTINEL);
        assertThat(output).contains("Could not send a record to merchant.status.changed.DLT: ");
    }
}