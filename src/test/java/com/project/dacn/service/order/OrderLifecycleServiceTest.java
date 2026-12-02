package com.project.dacn.service.order;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.constant.RefundRequestStatus;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.time.DatabaseClock;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.entity.auth.User;
import com.project.dacn.entity.identity.Customer;
import com.project.dacn.entity.order.Order;
import com.project.dacn.entity.order.RefundRequest;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.event.OrderEvent;
import com.project.dacn.event.OrderEventType;
import com.project.dacn.messaging.outbox.OrderEventOutbox;
import com.project.dacn.repository.catalog.VariantRepository;
import com.project.dacn.repository.order.OrderItemRepository;
import com.project.dacn.repository.order.OrderRepository;
import com.project.dacn.repository.order.RefundRequestRepository;
import com.project.dacn.repository.payment.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderLifecycleServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant DECIDED = Instant.parse("2026-12-01T11:00:00Z");

    @Mock OrderRepository orderRepository;
    @Mock PaymentRepository paymentRepository;
    @Mock OrderItemRepository orderItemRepository;
    @Mock VariantRepository variantRepository;
    @Mock RefundRequestRepository refundRequestRepository;
    @Mock OrderResponseAssembler responseAssembler;
    @Mock OrderEventOutbox outbox;
    @Mock DatabaseClock clock;

    private OrderLifecycleService service;
    private Order order;
    private Payment payment;

    @BeforeEach
    void setUp() {
        service = new OrderLifecycleService(orderRepository, paymentRepository, orderItemRepository,
                variantRepository, responseAssembler, outbox, clock,
                new ReservationPolicy(false, false, false), refundRequestRepository);
        ReflectionTestUtils.setField(service, "transactionLockBounds", false);
        order = Order.builder()
                .id(1L)
                .status(OrderStatus.COMPLETED)
                .total(new BigDecimal("20.00"))
                .customer(Customer.builder().id(7L).customerId("CUS_1").name("C")
                        .user(User.builder().id(9L).build()).build())
                .eventSequence(1L)
                .build();
        order.setOrderId("ORD_1");
        payment = payment(PaymentMethod.COD, PaymentStatus.PENDING);
    }

    @Test
    void paymentFromAnotherOrderFailsBeforeAppend() {
        Order other = Order.builder().id(2L).orderId("ORD_2").total(new BigDecimal("10.00")).build();
        Payment foreign = Payment.builder().id(3L).order(other)
                .method(PaymentMethod.COD).status(PaymentStatus.PENDING)
                .amount(new BigDecimal("10.00")).build();

        assertThatThrownBy(() -> service.recordPlaced(order, foreign, "TEST"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("payment does not belong to the order being recorded");
        verifyNoInteractions(outbox, clock);
    }

    @Test
    void paymentAmountMismatchFailsBeforeAppend() {
        order.setTotal(new BigDecimal("10.00"));
        Payment mismatched = Payment.builder().id(3L).order(order)
                .method(PaymentMethod.COD).status(PaymentStatus.PENDING)
                .amount(new BigDecimal("9.00")).build();

        assertThatThrownBy(() -> service.recordPlaced(order, mismatched, "TEST"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("payment amount must match the order total");
        verifyNoInteractions(outbox, clock);
    }

    @Test
    void requestRefundSavesPendingRowAndAppendsEvent() {
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(false);
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(NOW);

        service.requestRefund(7L, "ORD_1", "  Two fish arrived dead.  ");

        ArgumentCaptor<RefundRequest> saved = ArgumentCaptor.forClass(RefundRequest.class);
        verify(refundRequestRepository).save(saved.capture());
        RefundRequest refund = saved.getValue();
        assertThat(refund.getStatus()).isEqualTo(RefundRequestStatus.PENDING);
        assertThat(refund.getReason()).isEqualTo("Two fish arrived dead.");
        assertThat(refund.getRequestedAt()).isEqualTo(NOW);
        assertThat(refund.getOrder()).isSameAs(order);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUND_REQUESTED);
        OrderEvent event = onlyEvent();
        assertThat(event.eventType()).isEqualTo(OrderEventType.ORDER_REFUND_REQUESTED);
        assertThat(event.orderSequence()).isEqualTo(2L);
        assertThat(event.orderStatus()).isEqualTo(OrderStatus.REFUND_REQUESTED);
        assertThat(event.entryPoint()).isEqualTo("CUSTOMER_REFUND_REQUEST");
        verifyNoInteractions(orderItemRepository, variantRepository);
    }

    @Test
    void requestRefundRejectsNonOwner() {
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.requestRefund(99L, "ORD_1", "Two fish arrived dead."))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(refundRequestRepository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void requestRefundRejectsNonCompletedOrder() {
        order.setStatus(OrderStatus.CONFIRMED);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.requestRefund(7L, "ORD_1", "Two fish arrived dead."))
                .isInstanceOf(InvalidOrderStateException.class);

        verify(refundRequestRepository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void requestRefundRejectsExistingRow() {
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.requestRefund(7L, "ORD_1", "Two fish arrived dead."))
                .isInstanceOf(InvalidOrderStateException.class);

        verify(refundRequestRepository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void requestRefundRejectsShortReason() {
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(false);

        assertThatThrownBy(() -> service.requestRefund(7L, "ORD_1", "too short"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("refund reason must be between 10 and 1000 characters");

        verify(refundRequestRepository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void requestRefundAcceptsReasonOfExactlyTenCharacters() {
        String reason = "1234567890";
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(false);
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(NOW);

        service.requestRefund(7L, "ORD_1", reason);

        ArgumentCaptor<RefundRequest> saved = ArgumentCaptor.forClass(RefundRequest.class);
        verify(refundRequestRepository).save(saved.capture());
        assertThat(saved.getValue().getReason()).isEqualTo(reason);
    }

    @Test
    void requestRefundAcceptsReasonOfExactlyOneThousandCharacters() {
        String reason = "a".repeat(1000);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(false);
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(NOW);

        service.requestRefund(7L, "ORD_1", reason);

        ArgumentCaptor<RefundRequest> saved = ArgumentCaptor.forClass(RefundRequest.class);
        verify(refundRequestRepository).save(saved.capture());
        assertThat(saved.getValue().getReason()).isEqualTo(reason);
    }

    @Test
    void requestRefundRejectsReasonOfOneThousandOneCharacters() {
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(false);

        assertThatThrownBy(() -> service.requestRefund(7L, "ORD_1", "a".repeat(1001)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("refund reason must be between 10 and 1000 characters");

        verify(refundRequestRepository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void requestRefundReturnsAssemblerResponse() {
        OrderResponse sentinel = new OrderResponse("ORD_1", null, null,
                OrderStatus.REFUND_REQUESTED, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.existsByOrder_Id(1L)).thenReturn(false);
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(NOW);
        when(responseAssembler.toResponse(order)).thenReturn(sentinel);

        assertThat(service.requestRefund(7L, "ORD_1", "Two fish arrived dead."))
                .isSameAs(sentinel);
    }

    @Test
    void acceptRefundMarksConfirmedOnlinePaymentRefunded() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        RefundRequest refund = refund(RefundRequestStatus.PENDING);
        payment = payment(PaymentMethod.E_WALLET, PaymentStatus.CONFIRMED);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(DECIDED);

        service.acceptRefund("ORD_1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(refund.getStatus()).isEqualTo(RefundRequestStatus.APPROVED);
        assertThat(refund.getDecidedAt()).isEqualTo(DECIDED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        OrderEvent event = onlyEvent();
        assertThat(event.eventType()).isEqualTo(OrderEventType.ORDER_REFUNDED);
        assertThat(event.orderSequence()).isEqualTo(2L);
        assertThat(event.entryPoint()).isEqualTo("STAFF_REFUND_ACCEPT");
        verifyNoInteractions(orderItemRepository, variantRepository);
    }

    @Test
    void acceptRefundLeavesCodPaymentPending() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        RefundRequest refund = refund(RefundRequestStatus.PENDING);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(DECIDED);

        service.acceptRefund("ORD_1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(onlyEvent().eventType()).isEqualTo(OrderEventType.ORDER_REFUNDED);
    }

    @Test
    void acceptRefundLeavesUnconfirmedOnlinePaymentPending() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        RefundRequest refund = refund(RefundRequestStatus.PENDING);
        payment = payment(PaymentMethod.E_WALLET, PaymentStatus.PENDING);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(DECIDED);

        service.acceptRefund("ORD_1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(refund.getStatus()).isEqualTo(RefundRequestStatus.APPROVED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(onlyEvent().eventType()).isEqualTo(OrderEventType.ORDER_REFUNDED);
    }

    @Test
    void rejectRefundReturnsOrderToCompleted() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        RefundRequest refund = refund(RefundRequestStatus.PENDING);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(DECIDED);

        service.rejectRefund("ORD_1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(refund.getStatus()).isEqualTo(RefundRequestStatus.REJECTED);
        assertThat(refund.getDecidedAt()).isEqualTo(DECIDED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        OrderEvent event = onlyEvent();
        assertThat(event.eventType()).isEqualTo(OrderEventType.ORDER_REFUND_REJECTED);
        assertThat(event.orderSequence()).isEqualTo(2L);
        assertThat(event.entryPoint()).isEqualTo("STAFF_REFUND_REJECT");
        verifyNoInteractions(orderItemRepository, variantRepository);
    }

    @Test
    void acceptRefundRejectsOrderOutsideRefundState() {
        RefundRequest refund = refund(RefundRequestStatus.PENDING);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        // The order-status guard fires first; the row stub is present only to pin that order.
        lenient().when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund));

        assertThatThrownBy(() -> service.acceptRefund("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        assertThat(refund.getStatus()).isEqualTo(RefundRequestStatus.PENDING);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        verifyNoInteractions(outbox, paymentRepository);
    }

    @Test
    void rejectRefundRejectsOrderOutsideRefundState() {
        RefundRequest refund = refund(RefundRequestStatus.PENDING);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        lenient().when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund));

        assertThatThrownBy(() -> service.rejectRefund("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        assertThat(refund.getStatus()).isEqualTo(RefundRequestStatus.PENDING);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        verifyNoInteractions(outbox, paymentRepository);
    }

    @Test
    void acceptRefundRejectsDecidedRow() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund(RefundRequestStatus.APPROVED)));

        assertThatThrownBy(() -> service.acceptRefund("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        verifyNoInteractions(outbox, paymentRepository);
    }

    @Test
    void rejectRefundRejectsDecidedRow() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(refund(RefundRequestStatus.REJECTED)));

        assertThatThrownBy(() -> service.rejectRefund("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        verifyNoInteractions(outbox, paymentRepository);
    }

    @Test
    void acceptRefundRejectsMissingRow() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.acceptRefund("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        verifyNoInteractions(outbox, paymentRepository);
    }

    @Test
    void rejectRefundRejectsMissingRow() {
        order.setStatus(OrderStatus.REFUND_REQUESTED);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(refundRequestRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.rejectRefund("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        verifyNoInteractions(outbox, paymentRepository);
    }

    private OrderEvent onlyEvent() {
        ArgumentCaptor<OrderEvent> events = ArgumentCaptor.forClass(OrderEvent.class);
        verify(outbox).append(eq(1L), events.capture());
        return events.getValue();
    }

    private RefundRequest refund(RefundRequestStatus status) {
        return RefundRequest.builder()
                .order(order)
                .status(status)
                .reason("Two fish arrived dead.")
                .requestedAt(NOW)
                .build();
    }

    private Payment payment(PaymentMethod method, PaymentStatus status) {
        Payment result = Payment.builder()
                .id(2L)
                .order(order)
                .method(method)
                .status(status)
                .amount(new BigDecimal("20.00"))
                .build();
        result.setPaymentId("PAY_1");
        return result;
    }
}
