package com.project.dacn.service.order;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.constant.RefundRequestStatus;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.time.DatabaseClock;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.entity.order.Order;
import com.project.dacn.entity.order.RefundRequest;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.event.OrderEvent;
import com.project.dacn.event.OrderEventReason;
import com.project.dacn.event.OrderEventType;
import com.project.dacn.messaging.outbox.OrderEventOutbox;
import com.project.dacn.integration.payment.PaymentSettlementService.Result;
import com.project.dacn.repository.catalog.VariantRepository;
import com.project.dacn.repository.order.OrderItemRepository;
import com.project.dacn.repository.order.OrderRepository;
import com.project.dacn.repository.order.RefundRequestRepository;
import com.project.dacn.repository.payment.PaymentRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.hibernate.Session;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderLifecycleService {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderItemRepository orderItemRepository;
    private final VariantRepository variantRepository;
    private final OrderResponseAssembler responseAssembler;
    private final OrderEventOutbox outbox;
    private final DatabaseClock clock;
    private final ReservationPolicy reservationPolicy;
    private final RefundRequestRepository refundRequestRepository;

    @PersistenceContext
    private EntityManager entityManager;

    private volatile Boolean transactionLockBounds;

    /**
     * Appends the immutable placement fact in the caller's transaction.
     * The order and payment must already be persisted so the fact records
     * durable state and the outbox row can reference the order.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPlaced(Order order, Payment payment, String entryPoint) {
        if (order == null || order.getId() == null) {
            throw new IllegalStateException("order must be persisted before recording placement");
        }
        if (payment == null || payment.getId() == null) {
            throw new IllegalStateException("payment must be persisted before recording placement");
        }
        if (payment.getOrder() == null) {
            throw new IllegalStateException("payment must reference the order being recorded");
        }
        if (!order.getId().equals(payment.getOrder().getId())) {
            throw new IllegalStateException("payment does not belong to the order being recorded");
        }
        if (payment.getAmount() == null || order.getTotal() == null
                || payment.getAmount().compareTo(order.getTotal()) != 0) {
            throw new IllegalStateException("payment amount must match the order total");
        }
        if (order.getEventSequence() != 0) {
            throw new IllegalStateException("order already has a placement fact");
        }
        if (order.getCustomer() == null || order.getCustomer().getUser() == null) {
            throw new IllegalStateException("order customer must be persisted before recording placement");
        }

        OrderEvent event = OrderEvent.create(
                OrderEventType.ORDER_PLACED,
                order.getOrderId(),
                1L,
                clock.now(),
                order.getCustomer().getUser().getId(),
                order.getStatus(),
                payment.getStatus(),
                payment.getMethod(),
                order.getTotal(),
                null,
                UUID.randomUUID().toString(),
                entryPoint);
        outbox.append(order.getId(), event);
        order.setEventSequence(1L);
    }

    /** Staff acceptance is limited to a pending COD order whose cash payment is still due. */
    @Transactional
    public OrderResponse confirmCod(String orderId) {
        boundLockWait();
        Order order = lockOrder(orderId);
        requirePending(order);
        requireUnreleased(order);
        Payment payment = lockPayment(orderId);
        if (payment.getMethod() != PaymentMethod.COD) {
            throw new InvalidOrderStateException("online orders cannot be confirmed by staff");
        }
        if (payment.getStatus() != PaymentStatus.PENDING) {
            throw new InvalidOrderStateException("payment is not pending: " + payment.getStatus());
        }

        Instant occurredAt = clock.now();
        order.setStatus(OrderStatus.CONFIRMED);
        append(order, payment, OrderEventType.ORDER_CONFIRMED, null,
                occurredAt, "STAFF_ACCEPT_COD");
        return responseAssembler.toResponse(order);
    }

    /**
     * Rejects a pending order exactly once: stock is restored before the
     * durable release marker, and the marker, status, payment and fact commit
     * in the same transaction.
     */
    @Transactional
    public OrderResponse reject(String orderId) {
        boundLockWait();
        Order order = lockOrder(orderId);
        requirePending(order);
        requireUnreleased(order);
        Payment payment = lockPayment(orderId);

        Instant occurredAt = clock.now();
        releaseStock(order, occurredAt,
                orderItemRepository.findStockReleaseTargetsByOrderId(orderId));
        order.setCancellationReason(OrderEventReason.STAFF_REJECTED);
        order.setStatus(OrderStatus.CANCELLED);
        if (payment.getStatus() == PaymentStatus.PENDING) {
            payment.setStatus(PaymentStatus.FAILED);
        }
        append(order, payment, OrderEventType.ORDER_REJECTED, OrderEventReason.STAFF_REJECTED,
                occurredAt, "STAFF_REJECT");
        return responseAssembler.toResponse(order);
    }

    /**
     * Admin manual completion. Online orders need received money; COD orders
     * stay eligible while their payment is due, and completion records the
     * cash as received. Stock is untouched.
     */
    @Transactional
    public OrderResponse complete(String orderId) {
        boundLockWait();
        Order order = lockOrder(orderId);
        OrderStatus status = order.getStatus();
        if (status != OrderStatus.PENDING
                && status != OrderStatus.CONFIRMED
                && status != OrderStatus.SHIPPING) {
            throw new InvalidOrderStateException(
                    "order cannot be completed from: " + status);
        }
        requireUnreleased(order);
        Payment payment = lockPayment(orderId);
        PaymentStatus paymentStatus = payment.getStatus();
        boolean eligible = payment.getMethod() == PaymentMethod.COD
                ? paymentStatus == PaymentStatus.PENDING || paymentStatus == PaymentStatus.CONFIRMED
                : paymentStatus == PaymentStatus.CONFIRMED;
        if (!eligible) {
            throw new InvalidOrderStateException(
                    "order payment cannot support completion: " + paymentStatus);
        }

        Instant occurredAt = clock.now();
        settleCodOnCompletion(payment, occurredAt);
        order.setStatus(OrderStatus.COMPLETED);
        order.setGhnCompletionDueAt(null);
        append(order, payment, OrderEventType.ORDER_COMPLETED, null,
                occurredAt, "ADMIN_COMPLETE");
        return responseAssembler.toResponse(order);
    }

    /** Demo-only completion: verify all eligibility under the lifecycle locks. */
    @Transactional
    public void completeAutoDemo(String orderId) {
        boundLockWait();
        Order order = lockOrder(orderId);
        Payment payment = lockPayment(orderId);
        if (order.getStatus() == OrderStatus.COMPLETED) {
            return;
        }
        if ((order.getStatus() != OrderStatus.CONFIRMED && order.getStatus() != OrderStatus.SHIPPING)
                || order.getGhnOrderCode() == null || order.getGhnOrderCode().isBlank()
                || payment.getMethod() != PaymentMethod.VIETQR
                || payment.getStatus() != PaymentStatus.CONFIRMED
                || order.getStockReleasedAt() != null) {
            return;
        }
        order.setStatus(OrderStatus.COMPLETED);
        order.setGhnCompletionDueAt(null);
        append(order, payment, OrderEventType.ORDER_COMPLETED, null, clock.now(), "AUTO_DEMO_COMPLETE");
    }

    /** Customer request: one audited PENDING refund row for a completed, owned order. */
    @Transactional
    public OrderResponse requestRefund(Long customerId, String orderId, String reason) {
        boundLockWait();
        Order order = lockOrder(orderId);
        if (!order.getCustomer().getId().equals(customerId)) {
            throw new ResourceNotFoundException("order not found: " + orderId);
        }
        if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new InvalidOrderStateException(
                    "refund requires a completed order: " + order.getStatus());
        }
        if (refundRequestRepository.existsByOrder_Id(order.getId())) {
            throw new InvalidOrderStateException("refund already requested");
        }
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.length() < 10 || trimmed.length() > 1000) {
            throw new IllegalArgumentException(
                    "refund reason must be between 10 and 1000 characters");
        }
        Payment payment = lockPayment(orderId);
        Instant occurredAt = clock.now();
        refundRequestRepository.save(RefundRequest.builder()
                .order(order).status(RefundRequestStatus.PENDING)
                .reason(trimmed).requestedAt(occurredAt).build());
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        append(order, payment, OrderEventType.ORDER_REFUND_REQUESTED, null,
                occurredAt, "CUSTOMER_REFUND_REQUEST");
        return responseAssembler.toResponse(order);
    }

    /** Staff accept: records the decision and marks received online money refunded. */
    @Transactional
    public OrderResponse acceptRefund(String orderId) {
        boundLockWait();
        Order order = lockOrder(orderId);
        RefundRequest refund = requirePendingRefund(order, orderId);
        Payment payment = lockPayment(orderId);
        Instant occurredAt = clock.now();
        refund.setStatus(RefundRequestStatus.APPROVED);
        refund.setDecidedAt(occurredAt);
        if (payment.getMethod() != PaymentMethod.COD
                && payment.getStatus() == PaymentStatus.CONFIRMED) {
            payment.setStatus(PaymentStatus.REFUNDED);
        }
        order.setStatus(OrderStatus.REFUNDED);
        append(order, payment, OrderEventType.ORDER_REFUNDED, null,
                occurredAt, "STAFF_REFUND_ACCEPT");
        return responseAssembler.toResponse(order);
    }

    /** Staff reject: returns the order to COMPLETED and closes the request for good. */
    @Transactional
    public OrderResponse rejectRefund(String orderId) {
        boundLockWait();
        Order order = lockOrder(orderId);
        RefundRequest refund = requirePendingRefund(order, orderId);
        Payment payment = lockPayment(orderId);
        Instant occurredAt = clock.now();
        refund.setStatus(RefundRequestStatus.REJECTED);
        refund.setDecidedAt(occurredAt);
        order.setStatus(OrderStatus.COMPLETED);
        append(order, payment, OrderEventType.ORDER_REFUND_REJECTED, null,
                occurredAt, "STAFF_REFUND_REJECT");
        return responseAssembler.toResponse(order);
    }

    private RefundRequest requirePendingRefund(Order order, String orderId) {
        if (order.getStatus() != OrderStatus.REFUND_REQUESTED) {
            throw new InvalidOrderStateException(
                    "refund requires a pending request: " + order.getStatus());
        }
        RefundRequest refund = refundRequestRepository.findWithLockByOrder_OrderId(orderId)
                .orElseThrow(() -> new InvalidOrderStateException(
                        "refund request missing for order: " + orderId));
        if (refund.getStatus() != RefundRequestStatus.PENDING) {
            throw new InvalidOrderStateException("refund already decided: " + refund.getStatus());
        }
        return refund;
    }

    /** The caller holds the order lock; append the shipment fact in that same transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordShipmentStatus(Order order, Payment payment) {
        recordShipmentStatus(order, payment, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordShipmentStatus(Order order, Payment payment, Duration completionDelay) {
        OrderEventType type = switch (order.getStatus()) {
            case SHIPPING -> OrderEventType.ORDER_SHIPPED;
            case COMPLETED -> OrderEventType.ORDER_COMPLETED;
            default -> throw new IllegalArgumentException("not a shipment status: " + order.getStatus());
        };
        Instant occurredAt = clock.now();
        if (type == OrderEventType.ORDER_SHIPPED && completionDelay != null) {
            order.setGhnCompletionDueAt(occurredAt.plus(completionDelay));
        } else if (type == OrderEventType.ORDER_COMPLETED) {
            order.setGhnCompletionDueAt(null);
            settleCodOnCompletion(payment, occurredAt);
        }
        append(order, payment, type, null, occurredAt,
                completionDelay == null ? "GHN_STATUS" : OrderEvent.GHN_STATUS_DISPLAY_WINDOW_ENTRY_POINT);
    }

    public boolean canCompleteGhnDeliveryNow(Order order) {
        Instant dueAt = order.getGhnCompletionDueAt();
        return dueAt == null || !clock.now().isBefore(dueAt);
    }

    /** Only verified provider callbacks may enter this order-first transaction. */
    @Transactional
    public Result settleOnline(String orderId, BigDecimal amount, boolean success, String transactionId) {
        return settleOnlineInternal(orderId, amount, success, transactionId, false);
    }

    /** Simulation is ignored if cancellation or expiry won the lifecycle lock. */
    @Transactional
    public Result settleOnlineDemo(String orderId, BigDecimal amount, String transactionId) {
        return settleOnlineInternal(orderId, amount, true, transactionId, true);
    }

    private Result settleOnlineInternal(String orderId, BigDecimal amount, boolean success,
                                        String transactionId, boolean demo) {
        boundLockWait();
        if (orderId == null || orderId.isBlank()) {
            return Result.NOT_FOUND;
        }
        Order order = orderRepository.findWithLockByOrderId(orderId).orElse(null);
        if (order == null) {
            return Result.NOT_FOUND;
        }
        Payment payment = paymentRepository.findWithLockByOrder_OrderId(orderId)
                .orElseThrow(() -> new ReservationReviewRequiredException(orderId));
        if (payment.getMethod() == PaymentMethod.COD) {
            return Result.NOT_FOUND;
        }
        if (amount == null || payment.getAmount() == null
                || payment.getAmount().compareTo(amount) != 0) {
            return Result.AMOUNT_MISMATCH;
        }
        if (success && (transactionId == null || transactionId.isBlank())) {
            return Result.NOT_FOUND;
        }
        PaymentStatus status = payment.getStatus();
        if (status == PaymentStatus.CONFIRMED || status == PaymentStatus.REFUND_REQUIRED
                || status == PaymentStatus.REFUNDED) {
            // Never overwrite received-money evidence, even on a conflicting later callback.
            return Result.ALREADY_SETTLED;
        }
        if (demo && (status != PaymentStatus.PENDING || order.getStatus() != OrderStatus.PENDING
                || order.getStockReleasedAt() != null)) {
            return Result.SKIPPED;
        }
        if (payment.getMethod() == null || payment.getPaidAt() != null
                || payment.getTransactionId() != null
                || order.getTotal() == null || payment.getAmount().compareTo(order.getTotal()) != 0
                || (status != PaymentStatus.PENDING && status != PaymentStatus.FAILED)
                || (reservationPolicy.isActive() && order.getPaymentExpiresAt() == null)) {
            throw new ReservationReviewRequiredException(orderId);
        }
        List<OrderItemRepository.StockReleaseTarget> targets =
                orderItemRepository.findStockReleaseTargetsByOrderId(orderId);
        boolean reserved = order.getStatus() == OrderStatus.PENDING
                && status == PaymentStatus.PENDING && order.getStockReleasedAt() == null;
        boolean released = order.getStatus() == OrderStatus.CANCELLED
                && order.getStockReleasedAt() != null && order.getCancellationReason() != null;
        if (targets.isEmpty() || (!reserved && !released)) {
            throw new ReservationReviewRequiredException(orderId);
        }

        Instant occurredAt = clock.now();
        boolean expired = reserved && reservationPolicy.isActive()
                && !occurredAt.isBefore(order.getPaymentExpiresAt());
        if (demo && expired) {
            return Result.SKIPPED;
        }
        if (expired || (reserved && !success)) {
            releaseStock(order, occurredAt, targets);
            order.setStatus(OrderStatus.CANCELLED);
            payment.setStatus(PaymentStatus.FAILED);
            OrderEventReason reason = expired ? OrderEventReason.PAYMENT_EXPIRED : OrderEventReason.PAYMENT_FAILED;
            order.setCancellationReason(reason);
            append(order, payment, expired ? OrderEventType.ORDER_EXPIRED : OrderEventType.PAYMENT_FAILED,
                    reason, occurredAt, "PAYMENT_CALLBACK");
        }
        if (!success) {
            return released ? Result.ALREADY_SETTLED : Result.SETTLED;
        }

        payment.setPaidAt(occurredAt);
        payment.setTransactionId(transactionId);
        if (released || expired) {
            payment.setStatus(PaymentStatus.REFUND_REQUIRED);
            append(order, payment, OrderEventType.REFUND_REQUIRED, null, occurredAt, "PAYMENT_CALLBACK");
            return Result.REFUND_REQUIRED;
        }
        payment.setStatus(PaymentStatus.CONFIRMED);
        order.setStatus(OrderStatus.CONFIRMED);
        append(order, payment, OrderEventType.ORDER_CONFIRMED, null, occurredAt, "PAYMENT_CALLBACK");
        return Result.SETTLED;
    }

    /**
     * Claims at most one due order in a short per-order transaction.
     * Returns false when no eligible due candidate exists. A candidate whose
     * post-lock freshness check fails is consumed without any changes and
     * returns true. Missing targets, overflow or outbox failures roll back
     * stock, marker, state, sequence and facts together.
     */
    @Transactional
    public boolean expireNextDue() {
        return expireNextDue(Set.of());
    }

    /** Internal worker entry point: failed identities are bounded to this tick, not persisted. */
    @Transactional
    public boolean expireNextDue(Set<String> excludedOrderIds) {
        if (excludedOrderIds.size() > OrderExpiryWorker.MAX_CLAIMS_PER_TICK) {
            throw new IllegalArgumentException("too many excluded expiry candidates");
        }
        if (!reservationPolicy.isActive() || reservationPolicy.isSweepingPaused()) {
            return false;
        }
        boundLockWait();
        // A native entity result is fresh only when no prior managed snapshot can override it.
        boolean freshContext = entityManager.unwrap(Session.class).getStatistics().getEntityCount() == 0;
        var query = entityManager.createNativeQuery("""
                select o.* from orders o
                  join payments p on p.order_id = o.id
                 where o.payment_expires_at <= clock_timestamp()
                   and o.order_status = 'PENDING'
                   and o.stock_released_at is null
                   and o.cancellation_reason is null
                   and p.payment_method <> 'COD'
                   and p.payment_status = 'PENDING'
                   and p.paid_at is null
                   and p.payment_transaction_id is null
                   and p.payment_amount = o.order_total
                   and exists (select 1 from order_items oi where oi.order_id = o.id)
                   %s
                 order by o.payment_expires_at asc, o.id asc
                 limit 1
                 for update of o skip locked
                """.formatted(excludedOrderIds.isEmpty() ? "" : "and o.order_id not in (:excluded)"), Order.class);
        if (!excludedOrderIds.isEmpty()) {
            query.setParameter("excluded", excludedOrderIds);
        }
        List<?> candidates = query.getResultList();
        if (candidates.isEmpty()) {
            return false;
        }
        Order order = (Order) candidates.get(0);
        // The order lock is ours; re-read through the shared conventions.
        if (!freshContext) {
            entityManager.refresh(order, LockModeType.PESSIMISTIC_WRITE);
        }
        String orderId = order.getOrderId();
        Payment payment;
        if (freshContext) {
            // The inverse identity was loaded after the order lock; refresh acquires its payment lock.
            payment = order.getPayment();
            if (payment == null) {
                return true;
            }
        } else {
            payment = paymentRepository.findWithLockByOrder_OrderId(orderId)
                    .orElseThrow(() -> new ReservationReviewRequiredException(orderId));
        }
        entityManager.refresh(payment, LockModeType.PESSIMISTIC_WRITE);
        boolean reserved = order.getStatus() == OrderStatus.PENDING
                && order.getStockReleasedAt() == null
                && order.getCancellationReason() == null
                && order.getPaymentExpiresAt() != null
                && payment.getMethod() != null
                && payment.getMethod() != PaymentMethod.COD
                && payment.getStatus() == PaymentStatus.PENDING
                && payment.getPaidAt() == null
                && payment.getTransactionId() == null
                && payment.getAmount() != null && order.getTotal() != null
                && payment.getAmount().compareTo(order.getTotal()) == 0;
        if (!reserved) {
            // Stale scan: consume the claim without changes.
            return true;
        }
        // Lock historical rows, including hidden variants, before sampling the decision clock.
        List<OrderItemRepository.LockedStockReleaseTarget> targets =
                orderItemRepository.findLockedStockReleaseTargets(order.getId());
        if (targets.isEmpty() || targets.get(0).getTargetCount() != targets.size()) {
            throw new ExpiryCandidateFailure(orderId, new IllegalStateException("stock target not found"));
        }
        Instant occurredAt = clock.now();
        if (occurredAt.isBefore(order.getPaymentExpiresAt())) {
            return true;
        }

        try {
            releaseStock(order, occurredAt, targets);
        } catch (DataIntegrityViolationException | IllegalStateException error) {
            throw new ExpiryCandidateFailure(orderId, error);
        }
        order.setStatus(OrderStatus.CANCELLED);
        payment.setStatus(PaymentStatus.FAILED);
        order.setCancellationReason(OrderEventReason.PAYMENT_EXPIRED);
        try {
            append(order, payment, OrderEventType.ORDER_EXPIRED, OrderEventReason.PAYMENT_EXPIRED,
                    occurredAt, "EXPIRY_SWEEP");
        } catch (DataIntegrityViolationException error) {
            throw new ExpiryCandidateFailure(orderId, error);
        }
        return true;
    }

    private void releaseStock(Order order, Instant occurredAt,
                              List<? extends OrderItemRepository.StockReleaseTarget> targets) {
        requireUnreleased(order);
        for (OrderItemRepository.StockReleaseTarget target : targets) {
            Long quantity = target.getQuantity();
            if (quantity == null || quantity <= 0 || quantity > Integer.MAX_VALUE) {
                throw new IllegalStateException("invalid stock release quantity: " + quantity);
            }
            int updated = variantRepository.incrementStockNative(target.getVariantId(), quantity.intValue());
            if (updated != 1) {
                throw new IllegalStateException("stock target not found: " + target.getVariantId());
            }
        }
        order.setStockReleasedAt(occurredAt);
    }

    private Order lockOrder(String orderId) {
        return orderRepository.findWithLockByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "order not found: " + orderId));
    }

    private void boundLockWait() {
        if (transactionLockBounds == null) {
            transactionLockBounds = "PostgreSQL".equals(entityManager.unwrap(Session.class)
                    .doReturningWork(connection -> connection.getMetaData().getDatabaseProductName()));
        }
        if (transactionLockBounds) {
            // PostgreSQL ignores positive JPA lock hints; set the bound transaction-locally.
            entityManager.createNativeQuery("set local lock_timeout = '2s'").executeUpdate();
        }
    }

    private Payment lockPayment(String orderId) {
        return paymentRepository.findWithLockByOrder_OrderId(orderId)
                .orElseThrow(() -> new InvalidOrderStateException(
                        "payment not found for order: " + orderId));
    }

    private static void requirePending(Order order) {
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new InvalidOrderStateException(
                    "order is not pending: " + order.getStatus());
        }
    }

    private static void requireUnreleased(Order order) {
        if (order.getStockReleasedAt() != null) {
            throw new InvalidOrderStateException(
                    "order stock already released: " + order.getOrderId());
        }
    }

    /** COD cash is collected on delivery, so completing records it as received. */
    private static void settleCodOnCompletion(Payment payment, Instant occurredAt) {
        if (payment.getMethod() == PaymentMethod.COD
                && payment.getStatus() == PaymentStatus.PENDING) {
            payment.setStatus(PaymentStatus.CONFIRMED);
            payment.setPaidAt(occurredAt);
        }
    }

    private void append(Order order, Payment payment, OrderEventType eventType,
                        OrderEventReason reason, Instant occurredAt, String entryPoint) {
        long sequence = order.getEventSequence() + 1;
        OrderEvent event = OrderEvent.create(
                eventType,
                order.getOrderId(),
                sequence,
                occurredAt,
                order.getCustomer().getUser().getId(),
                order.getStatus(),
                payment.getStatus(),
                payment.getMethod(),
                order.getTotal(),
                reason,
                UUID.randomUUID().toString(),
                entryPoint);
        outbox.append(order.getId(), event);
        order.setEventSequence(sequence);
    }
}
