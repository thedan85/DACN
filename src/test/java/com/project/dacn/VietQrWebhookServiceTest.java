package com.project.dacn;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.entity.order.Order;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.payment.PaymentSettlementService;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookService;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.OrderService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VietQrWebhookServiceTest {
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final PaymentSettlementService settlement = mock(PaymentSettlementService.class);
    private final OrderService orders = mock(OrderService.class);
    private final VietQrWebhookService service = new VietQrWebhookService(payments, settlement, orders);
    private final VietQrWebhookRequest request = new VietQrWebhookRequest("ORD_1", new BigDecimal("100"), "TX_1");

    @Test
    void rejectsOtherPaymentMethodsBeforeSettlement() {
        Payment payment = Payment.builder().method(PaymentMethod.COD).build();
        when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        assertThatThrownBy(() -> service.handle(request)).isInstanceOf(InvalidOrderStateException.class);
        verifyNoInteractions(settlement, orders);
    }

    @Test
    void amountMismatchDoesNotShip() {
        Payment payment = payment(PaymentStatus.PENDING);
        when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(settlement.settle("ORD_1", new BigDecimal("100"), true, "TX_1"))
                .thenReturn(PaymentSettlementService.Result.AMOUNT_MISMATCH);
        assertThatThrownBy(() -> service.handle(request)).isInstanceOf(InvalidOrderStateException.class);
        verifyNoInteractions(orders);
    }

    @Test
    void refundedAndRefundRequiredNeverShip() {
        for (PaymentStatus status : new PaymentStatus[]{PaymentStatus.REFUNDED, PaymentStatus.REFUND_REQUIRED}) {
            Payment payment = payment(status);
            when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
            when(settlement.settle("ORD_1", new BigDecimal("100"), true, "TX_1"))
                    .thenReturn(PaymentSettlementService.Result.ALREADY_SETTLED);
            assertThat(service.handle(request).shipment()).isEqualTo("SKIPPED");
        }
        verifyNoInteractions(orders);
    }

    @Test
    void blankTransactionIdIsRejected() {
        assertThatThrownBy(() -> service.handle(new VietQrWebhookRequest("ORD_1", BigDecimal.TEN, " ")))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(settlement, orders);
    }

    @Test
    void shippingFailureDoesNotUndoSettlement() {
        Payment payment = payment(PaymentStatus.CONFIRMED);
        when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(settlement.settle("ORD_1", new BigDecimal("100"), true, "TX_1"))
                .thenReturn(PaymentSettlementService.Result.SETTLED);
        when(orders.shipOrderWithOutcome("ORD_1", null)).thenThrow(new IllegalStateException("unavailable"));
        assertThat(service.handle(request).shipment()).isEqualTo("FAILED");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
    }

    @Test
    void repeatedWebhookCanRetryAfterFailedBooking() {
        Payment payment = payment(PaymentStatus.CONFIRMED);
        when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(settlement.settle(eq("ORD_1"), any(), eq(true), anyString()))
                .thenReturn(PaymentSettlementService.Result.ALREADY_SETTLED);
        var response = mock(com.project.dacn.dto.response.order.OrderResponse.class);
        when(response.ghnOrderCode()).thenReturn("GHN_1");
        when(orders.shipOrderWithOutcome("ORD_1", null)).thenThrow(new IllegalStateException("unavailable"))
                .thenThrow(new IllegalStateException("unavailable"))
                .thenReturn(new OrderService.ShipmentBooking(response, false));
        assertThat(service.handle(request).shipment()).isEqualTo("FAILED");
        assertThat(service.handle(request).shipment()).isEqualTo("FAILED");
        assertThat(service.handle(new VietQrWebhookRequest("ORD_1", new BigDecimal("100"), "TX_2")).shipment())
                .isEqualTo("CREATED");
        verify(orders, times(3)).shipOrderWithOutcome("ORD_1", null);
    }

    @Test
    void alreadyBookedOrderNeverCallsShipping() {
        Payment payment = payment(PaymentStatus.CONFIRMED);
        payment.getOrder().setGhnOrderCode("GHN_1");
        when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(settlement.settle("ORD_1", new BigDecimal("100"), true, "TX_1"))
                .thenReturn(PaymentSettlementService.Result.ALREADY_SETTLED);
        assertThat(service.handle(request).shipment()).isEqualTo("ALREADY_BOOKED");
        verifyNoInteractions(orders);
    }

    @Test
    void bookedShippedOrCompletedOrdersAreAlreadyBooked() {
        for (OrderStatus status : new OrderStatus[]{OrderStatus.SHIPPING, OrderStatus.COMPLETED}) {
            Payment payment = payment(PaymentStatus.CONFIRMED);
            payment.getOrder().setStatus(status);
            payment.getOrder().setGhnOrderCode("GHN_1");
            when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
            when(settlement.settle("ORD_1", new BigDecimal("100"), true, "TX_1"))
                    .thenReturn(PaymentSettlementService.Result.ALREADY_SETTLED);
            assertThat(service.handle(request).shipment()).isEqualTo("ALREADY_BOOKED");
        }
        verifyNoInteractions(orders);
    }

    @Test
    void refundedPaymentIsSkippedEvenWhenShipmentAlreadyExists() {
        for (PaymentStatus status : new PaymentStatus[]{PaymentStatus.REFUNDED, PaymentStatus.REFUND_REQUIRED}) {
            Payment payment = payment(status);
            payment.getOrder().setGhnOrderCode("GHN_1");
            when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
            when(settlement.settle("ORD_1", new BigDecimal("100"), true, "TX_1"))
                    .thenReturn(PaymentSettlementService.Result.ALREADY_SETTLED);
            assertThat(service.handle(request).shipment()).isEqualTo("SKIPPED");
        }
        verifyNoInteractions(orders);
    }

    private Payment payment(PaymentStatus status) {
        Order order = Order.builder().status(OrderStatus.CONFIRMED).build();
        return Payment.builder().method(PaymentMethod.VIETQR).status(status).order(order).build();
    }
}
