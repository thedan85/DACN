package com.project.dacn;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.response.PageResponse;
import com.project.dacn.common.time.DatabaseClock;
import com.project.dacn.dto.request.order.StaffOrderStatusUpdateRequest;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.entity.auth.User;
import com.project.dacn.entity.catalog.Product;
import com.project.dacn.entity.catalog.Variant;
import com.project.dacn.entity.catalog.VariantAttributeValue;
import com.project.dacn.entity.catalog.AttributeValue;
import com.project.dacn.entity.catalog.Media;
import com.project.dacn.entity.identity.Customer;
import com.project.dacn.entity.order.Order;
import com.project.dacn.entity.order.OrderItem;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.shipping.ghn.GhnClient;
import com.project.dacn.mapper.order.OrderMapper;
import com.project.dacn.mapper.payment.PaymentMapper;
import com.project.dacn.messaging.outbox.OrderEventOutbox;
import com.project.dacn.repository.catalog.MediaRepository;
import com.project.dacn.repository.catalog.VariantRepository;
import com.project.dacn.repository.order.OrderItemRepository;
import com.project.dacn.repository.order.OrderRepository;
import com.project.dacn.repository.order.RefundRequestRepository;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.OrderLifecycleService;
import com.project.dacn.service.order.OrderResponseAssembler;
import com.project.dacn.service.order.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StaffOrderServiceTest {

    @Mock
    OrderRepository orderRepository;

    @Mock
    OrderItemRepository orderItemRepository;

    @Mock
    VariantRepository variantRepository;

    @Mock
    PaymentRepository paymentRepository;

    @Mock
    MediaRepository mediaRepository;

    @Mock
    RefundRequestRepository refundRequestRepository;

    @Mock
    OrderEventOutbox outbox;

    @Mock
    DatabaseClock clock;

    @Mock
    GhnClient ghnClient;

    OrderMapper orderMapper = Mappers.getMapper(OrderMapper.class);

    PaymentMapper paymentMapper = Mappers.getMapper(PaymentMapper.class);

    OrderService service;

    @BeforeEach
    void setUp() {
        OrderResponseAssembler responseAssembler = new OrderResponseAssembler(
                orderItemRepository, orderMapper, paymentMapper, mediaRepository,
                refundRequestRepository);
        OrderLifecycleService lifecycleService = new OrderLifecycleService(
                orderRepository, paymentRepository, orderItemRepository,
                variantRepository, responseAssembler, outbox, clock,
                new com.project.dacn.service.order.ReservationPolicy(false, false, false),
                refundRequestRepository);
        ReflectionTestUtils.setField(lifecycleService, "transactionLockBounds", false);
        service = new OrderService(orderRepository, responseAssembler, lifecycleService,
                orderItemRepository, variantRepository, paymentRepository, ghnClient);
    }

    @Test
    void staffListFiltersByStatus() {
        Pageable pageable = PageRequest.of(0, 20);
        Order order = order(OrderStatus.PENDING);
        when(orderRepository.searchForStaff("", OrderStatus.PENDING, pageable))
                .thenReturn(new PageImpl<>(List.of(order), pageable, 1));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        PageResponse<OrderResponse> page = service.listForStaff(
                OrderStatus.PENDING, null, pageable);

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent()).singleElement()
                .extracting(OrderResponse::status).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void staffListWithoutFilterReturnsAll() {
        Pageable pageable = PageRequest.of(0, 20);
        when(orderRepository.searchForStaff("", null, pageable))
                .thenReturn(new PageImpl<>(List.of(order(OrderStatus.CONFIRMED)), pageable, 1));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        assertThat(service.listForStaff(null, null, pageable).getContent()).hasSize(1);
    }

    @Test
    void staffListEnrichesItemsAndPaymentInOneBatch() {
        Pageable pageable = PageRequest.of(0, 20);
        Order order = order(OrderStatus.CONFIRMED);
        order.setPayment(payment(order, PaymentStatus.CONFIRMED));
        Variant variant = variant(20L);
        variant.setAttributeValues(List.of(VariantAttributeValue.builder()
                .variant(variant)
                .attributeValue(AttributeValue.builder().value("Blue").build())
                .build()));
        when(orderRepository.searchForStaff("", null, pageable))
                .thenReturn(new PageImpl<>(List.of(order), pageable, 1));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1")))
                .thenReturn(List.of(item(order, variant, 2)));
        when(mediaRepository.findForOrderItems(any(), any()))
                .thenReturn(List.of(Media.builder()
                        .product(variant.getProduct())
                        .url("https://img.test/thumb.webp").build()));

        OrderResponse response = service.listForStaff(null, null, pageable)
                .getContent().get(0);

        assertThat(response.items()).singleElement().satisfies(enriched -> {
            assertThat(enriched.productName()).isEqualTo("P");
            assertThat(enriched.thumbnail()).isEqualTo("https://img.test/thumb.webp");
            assertThat(enriched.attributes()).containsExactly("Blue");
        });
        assertThat(response.payment()).isNotNull();
        assertThat(response.payment().status()).isEqualTo(PaymentStatus.CONFIRMED);
        verify(mediaRepository).findForOrderItems(any(), any());
    }

    @Test
    void staffListTrimsSearchTerm() {
        Pageable pageable = PageRequest.of(0, 20);
        when(orderRepository.searchForStaff("swagger", null, pageable))
                .thenReturn(new PageImpl<>(List.of(order(OrderStatus.PENDING)), pageable, 1));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        assertThat(service.listForStaff(null, "  swagger  ", pageable).getContent())
                .hasSize(1);

        verify(orderRepository).searchForStaff("swagger", null, pageable);
    }

    @Test
    void staffListTreatsBlankSearchAsNoFilter() {
        Pageable pageable = PageRequest.of(0, 20);
        when(orderRepository.searchForStaff("", null, pageable))
                .thenReturn(new PageImpl<>(List.of(order(OrderStatus.PENDING)), pageable, 1));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        assertThat(service.listForStaff(null, "   ", pageable).getContent()).hasSize(1);

        verify(orderRepository).searchForStaff("", null, pageable);
    }

    @Test
    void acceptConfirmsPendingOrder() {
        Order order = order(OrderStatus.PENDING);
        Payment payment = payment(order, PaymentStatus.PENDING);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(Instant.parse("2026-11-12T10:00:00Z"));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        OrderResponse response = service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CONFIRMED));

        assertThat(response.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.getEventSequence()).isEqualTo(2L);
        verify(variantRepository, never()).incrementStockNative(any(), anyInt());
        verify(paymentRepository, never()).settle(anyString(), any(), any(), any(), any());
    }

    @Test
    void rejectCancelsRestocksAndFailsPendingPayment() {
        Order order = order(OrderStatus.PENDING);
        Variant first = variant(20L);
        Variant second = variant(21L);
        Payment payment = payment(order, PaymentStatus.PENDING);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));
        OrderItemRepository.StockReleaseTarget firstTarget = target(20L, 2L);
        OrderItemRepository.StockReleaseTarget secondTarget = target(21L, 3L);
        when(orderItemRepository.findStockReleaseTargetsByOrderId("ORD_1"))
                .thenReturn(List.of(firstTarget, secondTarget));
        when(variantRepository.incrementStockNative(20L, 2)).thenReturn(1);
        when(variantRepository.incrementStockNative(21L, 3)).thenReturn(1);
        when(clock.now()).thenReturn(Instant.parse("2026-11-12T10:00:00Z"));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of(
                item(order, first, 2), item(order, second, 3)));

        OrderResponse response = service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CANCELLED));

        assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(order.getCancellationReason()).isEqualTo(
                com.project.dacn.event.OrderEventReason.STAFF_REJECTED);
        assertThat(order.getStockReleasedAt()).isNotNull();
        assertThat(order.getEventSequence()).isEqualTo(2L);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getPaidAt()).isNull();
        assertThat(payment.getTransactionId()).isNull();
        verify(variantRepository).incrementStockNative(20L, 2);
        verify(variantRepository).incrementStockNative(21L, 3);
        verify(paymentRepository, never()).settle(anyString(), any(), any(), any(), any());
    }

    @Test
    void rejectLeavesSettledPaymentAlone() {
        Order order = order(OrderStatus.PENDING);
        Payment payment = payment(order, PaymentStatus.CONFIRMED);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(Instant.parse("2026-11-12T10:00:00Z"));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CANCELLED));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        verify(paymentRepository, never()).settle(anyString(), any(), any(), any(), any());
    }

    @Test
    void rejectNonPendingOrderThrows409() {
        when(orderRepository.findWithLockByOrderId("ORD_1"))
                .thenReturn(Optional.of(order(OrderStatus.CONFIRMED)));

        assertThatThrownBy(() -> service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CANCELLED)))
                .isInstanceOf(InvalidOrderStateException.class)
                .hasMessageContaining("CONFIRMED");
        verify(variantRepository, never()).incrementStockNative(any(), anyInt());
    }

    @Test
    void rejectMissingOrderThrows404() {
        when(orderRepository.findWithLockByOrderId("ORD_X")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateStatusByStaff("ORD_X",
                new StaffOrderStatusUpdateRequest(OrderStatus.CANCELLED)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void onlineOrderCannotBeConfirmedByStaff() {
        Order order = order(OrderStatus.PENDING);
        Payment payment = payment(order, PaymentStatus.PENDING, PaymentMethod.E_WALLET);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CONFIRMED)))
                .isInstanceOf(InvalidOrderStateException.class);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(variantRepository, never()).incrementStockNative(any(), anyInt());
        verify(paymentRepository, never()).settle(anyString(), any(), any(), any(), any());
    }

    @Test
    void rejectWithReleaseMarkerFailsClosed() {
        Order order = order(OrderStatus.PENDING);
        order.setStockReleasedAt(Instant.parse("2026-11-12T10:00:00Z"));
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CANCELLED)))
                .isInstanceOf(InvalidOrderStateException.class);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(variantRepository, never()).incrementStockNative(any(), anyInt());
    }

    @Test
    void unpaidOnlineOrderCannotBeCompleted() {
        Order order = order(OrderStatus.PENDING);
        Payment payment = payment(order, PaymentStatus.PENDING, PaymentMethod.E_WALLET);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> service.completeByAdmin("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(variantRepository, never()).incrementStockNative(any(), anyInt());
    }

    @Test
    void paidOnlineCompletionKeepsPaymentConfirmed() {
        Order order = order(OrderStatus.CONFIRMED);
        Instant paidAt = Instant.parse("2026-11-11T09:00:00Z");
        Payment payment = payment(order, PaymentStatus.CONFIRMED, PaymentMethod.E_WALLET);
        payment.setPaidAt(paidAt);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1")).thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(Instant.parse("2026-11-12T10:00:00Z"));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        service.completeByAdmin("ORD_1");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(payment.getPaidAt()).isEqualTo(paidAt);
        verify(paymentRepository, never()).settle(anyString(), any(), any(), any(), any());
    }

    @Test
    void staffCannotSetOtherStatuses() {
        assertThatThrownBy(() -> service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.SHIPPING)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CONFIRMED");
        verify(orderRepository, never()).findWithLockByOrderId(anyString());
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PENDING", "CONFIRMED", "SHIPPING"})
    void adminCanCompleteNonTerminalOrder(OrderStatus status) {
        Order order = order(status);
        Payment payment = payment(order, PaymentStatus.PENDING);
        order.setPayment(payment);
        when(orderRepository.findWithLockByOrderId("ORD_1"))
                .thenReturn(Optional.of(order));
        when(paymentRepository.findWithLockByOrder_OrderId("ORD_1"))
                .thenReturn(Optional.of(payment));
        when(clock.now()).thenReturn(Instant.parse("2026-11-12T10:00:00Z"));
        when(orderItemRepository.findByOrder_OrderIdIn(List.of("ORD_1"))).thenReturn(List.of());

        OrderResponse response = service.completeByAdmin("ORD_1");

        assertThat(response.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CONFIRMED);
        assertThat(payment.getPaidAt()).isEqualTo(Instant.parse("2026-11-12T10:00:00Z"));
        assertThat(order.getEventSequence()).isEqualTo(2L);
        verify(variantRepository, never()).incrementStockNative(any(), anyInt());
        verify(paymentRepository, never()).settle(anyString(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"CANCELLED", "COMPLETED"})
    void adminCannotCompleteTerminalOrder(OrderStatus status) {
        when(orderRepository.findWithLockByOrderId("ORD_1"))
                .thenReturn(Optional.of(order(status)));

        assertThatThrownBy(() -> service.completeByAdmin("ORD_1"))
                .isInstanceOf(InvalidOrderStateException.class)
                .hasMessageContaining(status.name());
    }

    @Test
    void adminCompleteMissingOrderThrows404() {
        when(orderRepository.findWithLockByOrderId("ORD_X")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.completeByAdmin("ORD_X"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    private Order order(OrderStatus status) {
        return Order.builder()
                .id(1L)
                .orderId("ORD_1")
                .customer(Customer.builder().id(7L).customerId("cust").name("C").phone("090")
                        .user(User.builder().id(7L).email("c@x.test").passwordHash("h").build())
                        .build())
                .status(status)
                .total(new BigDecimal("150000.00"))
                .address("addr").recipientName("C").phone("090")
                .eventSequence(1L)
                .build();
    }

    private OrderItemRepository.StockReleaseTarget target(long variantId, long quantity) {
        OrderItemRepository.StockReleaseTarget target =
                mock(OrderItemRepository.StockReleaseTarget.class);
        when(target.getVariantId()).thenReturn(variantId);
        when(target.getQuantity()).thenReturn(quantity);
        return target;
    }

    private Variant variant(Long id) {
        return Variant.builder().id(id).variantId("VAR_" + id).sku("SKU_" + id)
                .price(new BigDecimal("10.00")).stock(5)
                .product(Product.builder().productId("p").name("P").description("d").build())
                .build();
    }

    private OrderItem item(Order order, Variant variant, int quantity) {
        return OrderItem.builder().order(order).variant(variant)
                .quantity(quantity).unitPrice(variant.getPrice()).build();
    }

    private Payment payment(Order order, PaymentStatus status) {
        return payment(order, status, PaymentMethod.COD);
    }

    private Payment payment(Order order, PaymentStatus status, PaymentMethod method) {
        return Payment.builder().paymentId("PAY_1").order(order)
                .method(method).status(status)
                .amount(new BigDecimal("150000.00")).build();
    }
}
