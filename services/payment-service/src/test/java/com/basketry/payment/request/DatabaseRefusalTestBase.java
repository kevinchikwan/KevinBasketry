package com.basketry.payment.request;

import static com.basketry.payment.support.TopicReader.PATIENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockingDetails;

import com.basketry.payment.payment.ChargeOutcome;
import com.basketry.payment.payment.ChargeOutcome.Charged;
import com.basketry.payment.payment.PaymentTransactionRepository;
import com.basketry.payment.support.PaymentServiceTestBase;
import com.basketry.payment.support.TopicReader;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The database refuses a charge's row (DESIGN.md Section 2, payment-service),
 * so its own error text holds the row: the order, the merchant, the amount
 * ({@link #AMOUNT}, used by no other test) and the card's last 4 digits. The
 * full card number ({@link #CARD}) is never in the row, but is in the command
 * and the request. Neither is in any log line, nor is any of the database's
 * error text ({@link #DATABASE_TEXT}). Three ways, each called directly
 * (PaymentService) and through the charge listener:
 * <ul>
 *   <li>a CHECK added for the test refuses the amount: directly, the
 *       exception reaches the caller; through the listener, refused 5 times
 *       and dead-lettered;</li>
 *   <li>a lost race on (orderId, merchantId): the lookup is made to miss the
 *       row that is there, so the unique constraint refuses the insert, and the
 *       stored result is answered;</li>
 *   <li>a row refused only by the commit: directly, the exception reaches the
 *       caller; through the listener, refused 5 times and dead-lettered.</li>
 * </ul>
 * After each refusal the same charge succeeds (through the listener, the dead
 * letter replayed once the constraint is dropped), so every test has a line of its
 * own that shows the capture is not empty. No statement of the test holds the
 * amount: the constraints and the seed compute it. The subclasses differ only
 * in their log levels, each in its own context (basketry.test.context).
 */
@EmbeddedKafka(
        topics = {PaymentRequestKafkaTests.CHARGE_TOPIC, PaymentRequestKafkaTests.REFUND_TOPIC},
        partitions = 3,
        bootstrapServersProperty = "spring.kafka.bootstrap-servers",
        brokerProperties = "auto.create.topics.enable=false")
@TestPropertySource(properties = {
        "basketry.payment-requests.consumer.enabled=true",
        "basketry.payment-requests.retry-initial=50ms",
        "basketry.payment-requests.retry-max=200ms"})
abstract class DatabaseRefusalTestBase extends PaymentServiceTestBase {

    /** Approved by the mock (not in its table) and used by no other test. */
    static final String CARD = "4929117300567193";
    /** The digits a mask hides: catches a partial leak too. */
    static final String CARD_HEAD = CARD.substring(0, 12);
    static final String AMOUNT = "7193.46";
    /** The amount as the test's statements write it, so none of them holds it. */
    private static final String AMOUNT_SQL = "719346 / 100.0";
    static final long MERCHANT = 3;

    /** PostgreSQL's error text, in any of the three refusals. */
    static final List<String> DATABASE_TEXT = List.of(
            "FAILING ROW CONTAINS", "VIOLATES", "DETAIL:", "DUPLICATE KEY", "CONFLICTS WITH");

    /** Spring Kafka's line for a record that failed and will be tried again. */
    static final String RETRY_LINE = "Record in retry and not yet recovered";

    /** Our line for the refused charge's dead letter. */
    static final String DEAD_LETTER_LINE = " to order.merchant-charge.requested.DLT after an unexpected error: "
            + DataIntegrityViolationException.class.getName();

    private static final String CHECK = "ck_test_no_amount";
    private static final String DEFERRED = "ex_test_deferred";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private EmbeddedKafkaBroker broker;

    @MockitoSpyBean
    PaymentTransactionRepository spiedTransactions;

    static String chargeLine(long orderId) {
        return "Charge for order " + orderId + ", merchant " + MERCHANT + ": APPROVED (00)";
    }

    static String repeatLine(long orderId) {
        return "Repeated charge for order " + orderId + ", merchant " + MERCHANT
                + ": publishing the stored result again";
    }

    // --- a CHECK

    void refusedByACheckDirectly(long orderId) {
        addCheck();
        try {
            assertThatThrownBy(() -> payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(transactions.count()).isZero();
        } finally {
            dropConstraint(CHECK);
        }
        assertThat(payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD))).isInstanceOf(Charged.class);
    }

    void refusedByACheckThroughTheListener(long orderId) throws Exception {
        String deadLetter;
        addCheck();
        try {
            sendCharge(orderId);
            deadLetter = awaitTheDeadLetter(orderId);
            assertThat(transactions.count()).isZero();
        } finally {
            dropConstraint(CHECK);
        }
        send(orderId, deadLetter);
        awaitTheRow(orderId);
    }

    // --- a lost race

    void lostRaceDirectly(long orderId) {
        payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD));
        missTheFirstLookup(orderId);

        ChargeOutcome outcome = payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD));

        assertThat(outcome).isInstanceOf(Charged.class);
        assertThat(transactions.count()).isOne();
        assertThat(outboxRows()).hasSize(2);
    }

    void lostRaceThroughTheListener(long orderId) throws Exception {
        payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD));
        missTheFirstLookup(orderId);

        sendCharge(orderId);

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(outboxRows()).hasSize(2));
        assertThat(transactions.count()).isOne();
    }

    // --- refused at the commit

    void refusedByTheCommitDirectly(long orderId) {
        addDeferredExclusion();
        try {
            assertThatThrownBy(() -> payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD)))
                    .satisfies(e -> assertThat(PaymentRequestConsumerConfig.isRefusedRow(e))
                            .as("a refused row, so the listener's retries are limited").isTrue());
            assertThat(transactions.findByOrderIdAndMerchantId(orderId, MERCHANT)).isEmpty();
        } finally {
            dropConstraint(DEFERRED);
        }
        assertThat(payments.authorize(charge(orderId, MERCHANT, AMOUNT, CARD))).isInstanceOf(Charged.class);
    }

    void refusedByTheCommitThroughTheListener(long orderId) throws Exception {
        String deadLetter;
        addDeferredExclusion();
        try {
            sendCharge(orderId);
            deadLetter = awaitTheDeadLetter(orderId);
            assertThat(transactions.findByOrderIdAndMerchantId(orderId, MERCHANT)).isEmpty();
        } finally {
            dropConstraint(DEFERRED);
        }
        send(orderId, deadLetter);
        awaitTheRow(orderId);
    }

    // --- helpers

    private void addCheck() {
        jdbc.execute("ALTER TABLE payment_transaction ADD CONSTRAINT " + CHECK
                + " CHECK (amount <> " + AMOUNT_SQL + ")");
    }

    /**
     * A CHECK cannot be deferred, so the constraint is an exclusion on the
     * amount, checked at commit, and a row with the same amount (another
     * order) is there already. PostgreSQL's error text quotes both amounts.
     */
    private void addDeferredExclusion() {
        jdbc.execute("INSERT INTO payment_transaction (id, transaction_ref, order_id, merchant_id, amount,"
                + " card_last4, response_code, status, created_at) VALUES (nextval('payment_transaction_id_seq'),"
                + " 'TXN-SEED', 1, 4, " + AMOUNT_SQL + ", '0000', '00', 'APPROVED', CURRENT_TIMESTAMP)");
        jdbc.execute("ALTER TABLE payment_transaction ADD CONSTRAINT " + DEFERRED
                + " EXCLUDE USING btree (amount WITH =) DEFERRABLE INITIALLY DEFERRED");
    }

    private void dropConstraint(String name) {
        jdbc.execute("ALTER TABLE payment_transaction DROP CONSTRAINT " + name);
    }

    /**
     * The real repository, except that its first lookup of this order finds
     * nothing: the losing side of a race, whose insert must hit the unique
     * constraint.
     */
    private void missTheFirstLookup(long orderId) {
        doReturn(Optional.empty())
                .doAnswer(mockingDetails(spiedTransactions).getMockCreationSettings().getDefaultAnswer())
                .when(spiedTransactions).findByOrderIdAndMerchantId(orderId, MERCHANT);
    }

    private void sendCharge(long orderId) throws Exception {
        send(orderId, PaymentRequestKafkaTests.chargeRequest(orderId, MERCHANT, AMOUNT, CARD));
    }

    private void send(long orderId, String value) throws Exception {
        kafka.send(PaymentRequestKafkaTests.CHARGE_TOPIC, Long.toString(orderId), value).get();
    }

    /** Refused at every attempt, so the lines of every retry and of the dead letter are in the capture. */
    private String awaitTheDeadLetter(long orderId) {
        return TopicReader.readKey(broker, PaymentRequestKafkaTests.CHARGE_TOPIC + ".DLT", Long.toString(orderId), 1)
                .getFirst().value();
    }

    private void awaitTheRow(long orderId) {
        await().atMost(PATIENCE).until(() -> transactions.findByOrderIdAndMerchantId(orderId, MERCHANT).isPresent());
    }

    /**
     * What was logged since {@code from}, the capture's length when the test
     * began: an earlier test's lines are not this test's leak.
     */
    static String since(CapturedOutput output, int from) {
        return output.getAll().substring(from);
    }

    /** No line holds the card number, the refused amount, or the database's error text. */
    static void assertNoLineHoldsTheRow(String output) {
        List<String> leaked = output.lines()
                .filter(line -> {
                    String upper = line.toUpperCase(Locale.ROOT);
                    return upper.contains(CARD_HEAD) || upper.contains(AMOUNT)
                            || DATABASE_TEXT.stream().anyMatch(upper::contains);
                })
                .toList();
        assertThat(leaked).as("log lines that hold the card number, the row or the database's text").isEmpty();
    }
}
