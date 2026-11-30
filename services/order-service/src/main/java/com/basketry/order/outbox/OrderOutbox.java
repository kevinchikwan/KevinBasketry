package com.basketry.order.outbox;

import com.basketry.order.order.CustomerOrder;
import com.basketry.order.order.MerchantCharge;
import com.basketry.order.outbox.OrderEvents.OrderFailed;
import com.basketry.order.outbox.OrderEvents.OrderSucceeded;
import com.basketry.order.outbox.OrderEvents.Reason;
import com.basketry.order.order.OrderLine;
import com.basketry.order.order.OrderMerchants;
import com.basketry.order.order.OrderMerchants.OrderMerchant;
import com.basketry.order.order.OrderPlacement.Placed;
import com.basketry.order.outbox.OrderRequests.MerchantChargeRequested;
import com.basketry.order.outbox.OrderRequests.MerchantRefundRequested;
import com.basketry.order.outbox.OrderRequests.StockReleaseRequested;
import com.basketry.order.outbox.OrderRequests.StockReserveRequested;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes order-service's outbox rows (DESIGN.md Section 5, order-service
 * requests). Every method runs in the caller's transaction, the one that wrote
 * or changed the order, so the change and its rows commit together or not at
 * all. Every row is keyed by orderId and gets a new eventId.
 */
@Service
public class OrderOutbox {

    /** A comped merchant's commission: nothing was charged. */
    private static final BigDecimal NO_COMMISSION = new BigDecimal("0.00");

    private final OutboxRepository outbox;
    private final CardNumberScrub scrub;
    private final JsonMapper json;
    private final Clock clock;

    public OrderOutbox(OutboxRepository outbox, CardNumberScrub scrub, JsonMapper json, Clock clock) {
        this.outbox = outbox;
        this.scrub = scrub;
        this.json = json;
        this.clock = clock;
    }

    /** Checkout's requests: a charge per charge leg, then a reserve per line. Fails if no transaction is open. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCheckoutRequests(Placed placed, String cardNumber) {
        long orderId = placed.order().getId();
        for (MerchantCharge charge : placed.charges()) {
            UUID eventId = UUID.randomUUID();
            Instant now = clock.instant();
            write(OrderRequests.CHARGE_TOPIC, orderId, eventId, now, new MerchantChargeRequested(
                    OrderRequests.SCHEMA_VERSION, eventId, orderId, charge.getMerchantId(), charge.getAmount(),
                    cardNumber, now));
        }
        for (OrderLine line : placed.lines()) {
            UUID eventId = UUID.randomUUID();
            Instant now = clock.instant();
            write(OrderRequests.RESERVE_TOPIC, orderId, eventId, now, new StockReserveRequested(
                    OrderRequests.SCHEMA_VERSION, eventId, orderId, line.getProductId(), line.getQuantity(), now));
        }
    }

    /** A refund of a charged leg, by its transactionRef. Fails if no transaction is open. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRefund(long orderId, long merchantId, String transactionRef) {
        UUID eventId = UUID.randomUUID();
        Instant now = clock.instant();
        write(OrderRequests.REFUND_TOPIC, orderId, eventId, now, new MerchantRefundRequested(
                OrderRequests.SCHEMA_VERSION, eventId, orderId, merchantId, transactionRef, now));
    }

    /** A release of a line, with the line's quantity. Fails if no transaction is open. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRelease(long orderId, long productId, long quantity) {
        UUID eventId = UUID.randomUUID();
        Instant now = clock.instant();
        write(OrderRequests.RELEASE_TOPIC, orderId, eventId, now, new StockReleaseRequested(
                OrderRequests.SCHEMA_VERSION, eventId, orderId, productId, quantity, now));
    }

    /**
     * order.succeeded, in the transaction that decides SUCCEEDED. Every merchant
     * of the cart, from the stored rows (OrderMerchants): a comped merchant has
     * a commission of 0.00, and a commissionRate and transactionRef of null
     * (nothing was charged). Fails if no transaction is open.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSucceeded(CustomerOrder order, List<MerchantCharge> charges, List<OrderLine> lines) {
        UUID eventId = UUID.randomUUID();
        Instant now = clock.instant();
        write(OrderRequests.SUCCEEDED_TOPIC, order.getId(), eventId, now, new OrderSucceeded(
                OrderEvents.SCHEMA_VERSION, eventId, order.getId(), order.getOrderReference(),
                order.getBuyerAccountId(), order.getCouponCode(), order.getTotalAmount(),
                OrderMerchants.of(charges, lines).stream().map(OrderOutbox::merchant).toList(),
                lines.stream().map(line -> new OrderEvents.Item(line.getProductId(), line.getMerchantId(),
                        line.getQuantity(), line.getUnitPrice(), line.getLineAmount())).toList(),
                now));
    }

    /** order.failed, each time the order becomes FAILED. Fails if no transaction is open. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordFailed(CustomerOrder order, List<Reason> reasons) {
        UUID eventId = UUID.randomUUID();
        Instant now = clock.instant();
        write(OrderRequests.FAILED_TOPIC, order.getId(), eventId, now, new OrderFailed(OrderEvents.SCHEMA_VERSION,
                eventId, order.getId(), order.getOrderReference(), reasons, now));
    }

    /**
     * The timer's cancel (DESIGN.md Section 2, order-service): every row of the
     * order still PENDING on a charge or reserve topic becomes CANCELLED, with
     * its card number removed, in the caller's transaction. A row the relay is
     * sending at that moment can still reach the broker; whichever of the two
     * marks comes first wins, and each removes the card number.
     *
     * @return how many rows this call cancelled
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int cancelUnsentRequests(long orderId) {
        List<OutboxEvent> unsent = outbox.findByMessageKeyAndStatusAndTopicInOrderByIdAsc(
                Long.toString(orderId), OutboxStatus.PENDING, OrderRequests.CANCELLABLE_TOPICS);
        int cancelled = 0;
        for (OutboxEvent row : unsent) {
            cancelled += outbox.markCancelled(row.getId(), scrub.scrubbed(row.getPayload()));
        }
        return cancelled;
    }

    private static OrderEvents.Merchant merchant(OrderMerchant merchant) {
        MerchantCharge leg = merchant.charge();
        return leg == null
                ? new OrderEvents.Merchant(merchant.merchantId(), merchant.subtotal(), merchant.discount(),
                        merchant.amount(), null, NO_COMMISSION, null)
                : new OrderEvents.Merchant(merchant.merchantId(), merchant.subtotal(), merchant.discount(),
                        merchant.amount(), leg.getCommissionRate(), leg.getCommission(), leg.getTransactionRef());
    }

    private void write(String topic, long orderId, UUID eventId, Instant now, Object request) {
        outbox.save(new OutboxEvent(eventId, topic, Long.toString(orderId), json.writeValueAsString(request), now));
    }
}
