package com.basketry.order.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import com.basketry.order.outbox.OrderRequests;
import com.basketry.order.outbox.OutboxEvent;
import com.basketry.order.outbox.OutboxRelay;
import com.basketry.order.outbox.OutboxStatus;
import com.basketry.order.support.LogLevelsRestored;
import com.basketry.order.support.LogLine;
import com.basketry.order.support.OrderServiceTestBase;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

/**
 * The card number while a charge request's outbox row is PENDING (DESIGN.md
 * Section 2, order-service, the card number): the ROOT logger at TRACE, so
 * Hibernate's entity printer, its parameter logging, its statement registry
 * and (in postgresTest) the PostgreSQL driver are turned up through their
 * packages, as a debugging session would. Only application.yml's holds keep
 * them at INFO (ApplicationFileTests): a setting for the exact name is the
 * only thing that overrides them, and this test sets none. The checkout
 * writes the PENDING row; the relay reads it, sends it and scrubs it.
 *
 * <p>Not turned up, because they print whole records and DESIGN.md Section 5
 * says never to run them at TRACE: the Kafka client (org.apache.kafka, and the
 * embedded broker's kafka.*) and Spring's DefaultKafkaProducerFactory.
 * Testcontainers' loggers stay at INFO too (container setup, no card).
 *
 * <p>A level set by a test context stays in force for the test classes after
 * it, which run in the same JVM (a first version left ROOT at TRACE and its own
 * log pattern for the rest of the suite). So LogLevelsRestored puts the levels
 * back, and the test reads Spring Boot's default line format (LogLine).
 */
@ExtendWith(OutputCaptureExtension.class)
@EmbeddedKafka(
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@TestPropertySource(properties = {
        "logging.level.root=TRACE",
        "logging.level.org.apache.kafka=INFO",
        "logging.level.kafka=INFO",
        "logging.level.state.change.logger=INFO",
        "logging.level.org.springframework.kafka.core.DefaultKafkaProducerFactory=DEBUG",
        "logging.level.org.testcontainers=INFO",
        "logging.level.com.github.dockerjava=INFO",
        "logging.level.tc=INFO"})
class PendingCardNumberLoggingTests extends OrderServiceTestBase {

    /** Approved by payment-service's mock (not in its table), as in CardNumberLeakTests. */
    private static final String SENTINEL = "4929117300568841";
    /** The digits a mask hides: catches a partial leak too, not only the whole number. */
    private static final String SENTINEL_HEAD = SENTINEL.substring(0, 12);

    /** The held packages: none of them may log below INFO here. */
    private static final List<String> HELD =
            List.of("org.hibernate.orm.core", "org.hibernate.orm.jdbc", "org.hibernate.orm.resource", "org.postgresql");

    /** Every other logger the properties above set. */
    @RegisterExtension
    static final LogLevelsRestored LEVELS = new LogLevelsRestored("org.apache.kafka", "kafka", "state.change.logger",
            "org.springframework.kafka.core.DefaultKafkaProducerFactory", "org.testcontainers",
            "com.github.dockerjava", "tc");

    @Autowired
    private OutboxRelay relay;

    /**
     * Mutations, each removing one of application.yml's lines:
     * org.hibernate.orm.core (the entity printer prints the outbox row with
     * its payload at DEBUG); org.hibernate.orm.jdbc (bind and extract print
     * the payload at TRACE); org.hibernate.orm.resource (a statement's
     * toString, H2's and the driver's both with the values);
     * org.postgresql (the driver's Bind line, postgresTest only). Each run
     * fails first on "a held logger logged below INFO", and its captured
     * output holds the number.
     */
    @Test
    void thePendingCardNumberIsInNoLogLine(CapturedOutput output) {
        givenBuyer();
        givenProduct(10, MERCHANT, "2.50");
        givenMerchant(MERCHANT, "5.00");

        checkout(command("key-0001", SENTINEL, "2.50", 10, 1));
        // The window: the charge request's row is PENDING and holds the number.
        OutboxEvent charge = chargeRequest();
        assertThat(charge.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(charge.getPayload()).contains(SENTINEL);

        assertThat(relay.publishPending()).isTrue();
        assertThat(chargeRequest().getStatus()).isEqualTo(OutboxStatus.SENT);

        String all = output.getAll();
        List<LogLine> lines = LogLine.in(all);
        // Without these the checks below would pass on a capture at INFO.
        assertThat(lines.stream().filter(line -> line.level().equals("TRACE")).count())
                .as("TRACE lines captured").isGreaterThan(100);
        assertThat(lines).as("Hibernate TRACE lines (outside the held packages)")
                .anyMatch(line -> line.level().equals("TRACE") && line.isUnder("org.hibernate"));
        LogLine.assertEachLogged(lines, "org.springframework.orm", "org.springframework.kafka", "com.zaxxer.hikari",
                "com.basketry");
        assertThat(lines).as("a held logger logged below INFO")
                .noneMatch(line -> (line.level().equals("DEBUG") || line.level().equals("TRACE"))
                        && HELD.stream().anyMatch(line::isUnder));
        assertThat(all).doesNotContain(SENTINEL_HEAD);
    }

    private OutboxEvent chargeRequest() {
        return outboxRows().stream()
                .filter(event -> event.getTopic().equals(OrderRequests.CHARGE_TOPIC))
                .findFirst().orElseThrow();
    }
}
