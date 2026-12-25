package com.basketry.inventory.web;

import static com.basketry.inventory.support.TopicReader.PATIENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

/**
 * Only in postgresTest: PostgreSQL refuses a stock or reservation row, at the
 * levels the service runs with (no logger turned up): the production case.
 * Nothing of the row or of the database's text is in a line or an answer. Here
 * the reserve also goes through the real listener, whose every retry is a
 * refusal of its own. Its own context (basketry.test.context). The canary of
 * each test is the handler's line, the other order's reserve or Spring Kafka's
 * retry line.
 */
@Tag("postgres")
@ExtendWith(OutputCaptureExtension.class)
@EmbeddedKafka(
        topics = {RefusedRowAtDefaultLevelsTests.RESERVE_TOPIC, RefusedRowAtDefaultLevelsTests.RELEASE_TOPIC},
        partitions = 3,
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@TestPropertySource(properties = {
        "basketry.stock-requests.consumer.enabled=true",
        "basketry.stock-requests.retry-initial=50ms",
        "basketry.stock-requests.retry-max=200ms",
        "basketry.test.context=refused-row-default-levels"})
class RefusedRowAtDefaultLevelsTests extends DatabaseRefusalTestBase {

    static final String RESERVE_TOPIC = "order.stock-reserve.requested";
    static final String RELEASE_TOPIC = "order.stock-release.requested";

    /** Spring Kafka's line for a record that failed and will be tried again. */
    private static final String RETRY_LINE = "Record in retry and not yet recovered";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    /**
     * Mutations: application.yml's org.hibernate.orm.jdbc.error line removed
     * (Hibernate logs the failing row at WARN); the catch-all handler removed
     * (the exception leaves MockMvc unanswered); the handler logs the exception
     * besides its class.
     */
    @Test
    void aRefusedAdjustmentIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(adjustmentRefusedByACheck());

        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNothingOfTheRowIn(since(output, from));
    }

    /**
     * Mutations: the catch-all handler removed; the handler logs the exception
     * besides its class. It cannot detect application.yml's
     * org.springframework.orm.jpa line removed, which needs DEBUG
     * (RefusedRowAtRootTraceTests).
     */
    @Test
    void anAdjustmentRefusedByTheCommitIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        assertNothingOfTheRowIn(adjustmentRefusedByTheCommit());

        assertThat(since(output, from)).contains(UNEXPECTED);
        assertNothingOfTheRowIn(since(output, from));
    }

    /** Mutation: application.yml's org.hibernate.orm.jdbc.error line removed. */
    @Test
    void aRefusedReserveIsInNoLineAtTheServicesLevels(CapturedOutput output) {
        int from = output.getAll().length();
        reserveRefusedByACheck();

        assertThat(since(output, from)).contains("Reserved 2 of product 42 for order 8");
        assertNothingOfTheRowIn(since(output, from));
    }

    /**
     * The same mutation: the row at WARN, at every retry. The lines are read
     * before the constraint is dropped, because the row is then stored and the
     * service logs its quantity.
     */
    @Test
    void aReserveRefusedThroughTheListenerIsInNoLineAtTheServicesLevels(CapturedOutput output) throws Exception {
        int from = output.getAll().length();
        givenStock(42, 10);
        String logged;
        refuseTheQuantity();
        try {
            kafka.send(RESERVE_TOPIC, "7", "{\"schemaVersion\":1,\"orderId\":7,\"productId\":42,\"quantity\":"
                    + REFUSED_QUANTITY + "}").get();
            await().atMost(PATIENCE).until(() -> since(output, from).split(RETRY_LINE, -1).length > 2);
            logged = since(output, from);
            assertThat(reservations.count()).isZero();
        } finally {
            allowTheQuantity();
        }

        assertNothingOfTheRowIn(logged);
        await().atMost(PATIENCE).until(() -> reservations.count() == 1);
        assertThat(reservation(7, 42).getQuantity()).isEqualTo(REFUSED_QUANTITY);
        assertThat(quantityOf(42)).isEqualTo(10);
    }
}