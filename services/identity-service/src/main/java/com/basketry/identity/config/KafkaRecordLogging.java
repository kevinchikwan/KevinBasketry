package com.basketry.identity.config;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.support.KafkaUtils;
import org.springframework.kafka.support.ProducerListener;

/**
 * How Spring Kafka writes a record into a log line: its place only, never its
 * value (as order-service and payment-service). identity-service sends only
 * dead letters, and a malformed record can hold anything, an email for one.
 *
 * <ul>
 *   <li>The record formatter: Spring's default for a producer record is its
 *       {@code toString()}, value included, which KafkaTemplate logs when
 *       sending at TRACE level. The consumer default is already
 *       topic-partition@offset; it is set here too, so the rule does not
 *       depend on a default.</li>
 *   <li>The producer listener: Spring Boot's default, LoggingProducerListener,
 *       logs the key and up to 100 characters of the value at ERROR when a send
 *       fails. This one logs the topic only: a dead letter's key is the bad
 *       record's own, and the "Sending record" line before it already says
 *       which record it was. Boot uses it because it is a ProducerListener
 *       bean.</li>
 * </ul>
 *
 * <p>Neither covers the Kafka client's own TRACE logging
 * ({@code org.apache.kafka.clients}) or Spring's DefaultKafkaProducerFactory,
 * which print whole records: never run them at TRACE (DESIGN.md Section 5). Nor
 * Spring Messaging's {@code HandlerMethod}, which application.yml holds at INFO.
 */
@Configuration(proxyBeanMethods = false)
class KafkaRecordLogging {

    private static final Logger log = LoggerFactory.getLogger(KafkaRecordLogging.class);

    KafkaRecordLogging() {
        KafkaUtils.setProducerRecordFormatter(record -> record.topic() + "-" + record.partition());
        KafkaUtils.setConsumerRecordFormatter(
                record -> record.topic() + "-" + record.partition() + "@" + record.offset());
    }

    @Bean
    ProducerListener<Object, Object> kafkaProducerListener() {
        return new ProducerListener<>() {
            @Override
            public void onError(ProducerRecord<Object, Object> record, RecordMetadata metadata, Exception failure) {
                log.error("Could not send a record to {}: {}", record.topic(), failure.getClass().getName());
            }
        };
    }
}