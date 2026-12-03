package com.project.dacn.service.order;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.response.PageResponse;
import com.project.dacn.dto.request.order.ShipOrderRequest;
import com.project.dacn.dto.request.order.StaffOrderStatusUpdateRequest;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.entity.order.Order;
import com.project.dacn.entity.order.OrderItem;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.shipping.ghn.GhnAutoAdvanceService;
import com.project.dacn.integration.shipping.ghn.GhnClient;
import com.project.dacn.integration.shipping.ghn.GhnStatusMapper;
import com.project.dacn.integration.shipping.ghn.dto.GhnCreateOrderRequest;
import com.project.dacn.repository.catalog.VariantRepository;
import com.project.dacn.repository.order.OrderItemRepository;
import com.project.dacn.repository.order.OrderRepository;
import com.project.dacn.repository.payment.PaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class OrderService {

    private static final int MAX_ORDER_SEARCH_LENGTH = 100;

    private final OrderRepository orderRepository;
    private final OrderResponseAssembler responseAssembler;
    private final OrderLifecycleService orderLifecycleService;
    private final OrderItemRepository orderItemRepository;
    private final VariantRepository variantRepository;
    private final PaymentRepository paymentRepository;
    private final GhnClient ghnClient;

    private ObjectProvider<GhnAutoAdvanceService> ghnAutoAdvance;

    @Autowired
    public void setGhnAutoAdvance(ObjectProvider<GhnAutoAdvanceService> ghnAutoAdvance) {
        this.ghnAutoAdvance = ghnAutoAdvance;
    }

    public PageResponse<OrderResponse> list(Long customerId, OrderStatus status, String q,
                                            Instant createdAfter, Pageable pageable) {
        String query = q == null ? "" : q.trim();
        if (query.length() > MAX_ORDER_SEARCH_LENGTH) {
            throw new IllegalArgumentException(
                    "order search query must be at most " + MAX_ORDER_SEARCH_LENGTH + " characters");
        }
        Page<Order> page = orderRepository.searchForCustomer(
                customerId, query, status, createdAfter, pageable);
        return PageResponse.from(page, responseAssembler.toResponses(page.getContent()));
    }

    public OrderResponse get(Long customerId, String orderId) {
        Order order = orderRepository.findWithCustomerByOrderIdAndCustomer_Id(orderId, customerId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "order not found: " + orderId));
        return responseAssembler.toResponse(order);
    }

    /**
     * Shop owner/employee view: every order, newest first, optionally filtered
     * by status and a keyword matching the order id or customer contact details.
     */
    public PageResponse<OrderResponse> listForStaff(OrderStatus status, String q, Pageable pageable) {
        String query = q == null ? "" : q.trim();
        Page<Order> page = orderRepository.searchForStaff(query, status, pageable);
        return PageResponse.from(page, responseAssembler.toResponses(page.getContent()));
    }

    /**
     * Accept (CONFIRMED) or reject (CANCELLED) a pending order. The shared
     * lifecycle service serializes the decision with payment settlement,
     * restores stock once on rejection, and records the lifecycle fact.
     */
    @Transactional
    public OrderResponse updateStatusByStaff(String orderId, StaffOrderStatusUpdateRequest request) {
        OrderStatus target = request == null ? null : request.status();
        if (target != OrderStatus.CONFIRMED && target != OrderStatus.CANCELLED) {
            throw new IllegalArgumentException("staff can only set CONFIRMED or CANCELLED");
        }
        return target == OrderStatus.CONFIRMED
                ? orderLifecycleService.confirmCod(orderId)
                : orderLifecycleService.reject(orderId);
    }

    /**
     * Admin override: mark an eligible non-terminal order completed manually.
     * The shared lifecycle keeps unpaid online orders ineligible; COD orders
     * remain allowed and keep their payment and stock unchanged.
     */
    @Transactional
    public OrderResponse completeByAdmin(String orderId) {
        return orderLifecycleService.complete(orderId);
    }

    @Transactional
    public OrderResponse requestRefund(Long customerId, String orderId, String reason) {
        return orderLifecycleService.requestRefund(customerId, orderId, reason);
    }

    @Transactional
    public OrderResponse acceptRefund(String orderId) {
        return orderLifecycleService.acceptRefund(orderId);
    }

    @Transactional
    public OrderResponse rejectRefund(String orderId) {
        return orderLifecycleService.rejectRefund(orderId);
    }

    // shortcut: the GHN call holds the order lock for at most the read timeout; move it outside the transaction if ship traffic grows.
    @Transactional
    public OrderResponse shipOrder(String orderId, ShipOrderRequest request) {
        return shipOrderWithOutcome(orderId, request).order();
    }

    public record ShipmentBooking(OrderResponse order, boolean alreadyBooked) {}

    @Transactional
    public ShipmentBooking shipOrderWithOutcome(String orderId, ShipOrderRequest request) {
        Order order = orderRepository.findWithLockByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("order not found: " + orderId));
        if (StringUtils.hasText(order.getGhnOrderCode())
                && (order.getStatus() == OrderStatus.CONFIRMED
                    || order.getStatus() == OrderStatus.SHIPPING
                    || order.getStatus() == OrderStatus.COMPLETED)) {
            return new ShipmentBooking(responseAssembler.toResponse(order), true);
        }
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            throw new InvalidOrderStateException("order is not confirmed: " + order.getStatus());
        }
        if (order.getGhnOrderCode() != null) {
            throw new InvalidOrderStateException("order already has GHN order: " + order.getGhnOrderCode());
        }
        mergeShipAddress(order, request);
        if (!StringUtils.hasText(order.getShippingProvince())
                || !StringUtils.hasText(order.getShippingWard())) {
            throw new InvalidOrderStateException("order has no GHN address");
        }
        Payment payment = requireShippablePayment(orderId);
        List<OrderItem> items = orderItemRepository.findByOrder_OrderId(orderId);
        int units = items.stream().mapToInt(OrderItem::getQuantity).sum();
        if (units * 500 >= 20_000) {
            throw new InvalidOrderStateException("order exceeds GHN 20 kg limit");
        }
        GhnCreateOrderRequest ghnRequest = buildGhnRequest(
                order, payment, items, Math.max(500, units * 500));
        GhnClient.CreatedOrder created = ghnClient.createOrder(ghnRequest);
        order.setGhnOrderCode(created.orderCode());
        if (ghnAutoAdvance != null) {
            GhnAutoAdvanceService autoAdvance = ghnAutoAdvance.getIfAvailable();
            if (autoAdvance != null) {
                autoAdvance.schedule(orderId, created.orderCode());
            }
        }
        return new ShipmentBooking(responseAssembler.toResponse(order), false);
    }

    @Transactional
    public void applyGhnEvent(String ghnOrderCode, String clientOrderCode,
            GhnStatusMapper.Event event) {
        Order order = findLockedOrder(ghnOrderCode, clientOrderCode);
        if (order == null) {
            log.info("Ignoring GHN callback for unknown order {} / {}", ghnOrderCode, clientOrderCode);
            return;
        }
        switch (event) {
            case SHIPPING -> moveToShipping(order);
            case DELIVERED -> moveToCompleted(order);
            case CANCELLED -> cancelFromGhn(order, false);
            case RETURNED -> cancelFromGhn(order, true);
            case NONE -> log.info("Ignoring GHN status for order {}", order.getOrderId());
        }
    }

    /**
     * Locks by GHN code first. A manual GHN order may only fall back to the
     * internal order id after staff confirmation, so PENDING is never advanced.
     */
    private Order findLockedOrder(String ghnOrderCode, String clientOrderCode) {
        if (StringUtils.hasText(ghnOrderCode)) {
            Order order = orderRepository.findWithLockByGhnOrderCode(ghnOrderCode).orElse(null);
            if (order != null) {
                return order;
            }
        }
        if (!StringUtils.hasText(clientOrderCode)) {
            return null;
        }
        Order order = orderRepository.findWithLockByOrderId(clientOrderCode).orElse(null);
        if (order == null) {
            return null;
        }
        if (order.getStatus() == OrderStatus.PENDING) {
            log.info("Ignoring GHN callback for pending order {}", order.getOrderId());
            return null;
        }
        if (order.getGhnOrderCode() == null) {
            order.setGhnOrderCode(ghnOrderCode);
        } else if (!order.getGhnOrderCode().equals(ghnOrderCode)) {
            log.warn("Ignoring GHN callback for order {} with stored code {}",
                    order.getOrderId(), order.getGhnOrderCode());
            return null;
        }
        return order;
    }

    private void moveToShipping(Order order) {
        if (order.getStatus() == OrderStatus.SHIPPING) {
            return;
        }
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            log.info("Ignoring SHIPPING for order {} in status {}",
                    order.getOrderId(), order.getStatus());
            return;
        }
        Payment payment = paymentRepository.findByOrder_OrderId(order.getOrderId()).orElse(null);
        if (!isShippable(payment)) {
            log.warn("Ignoring SHIPPING for unpaid order {}", order.getOrderId());
            return;
        }
        order.setStatus(OrderStatus.SHIPPING);
        orderLifecycleService.recordShipmentStatus(order, payment);
    }

    private void moveToCompleted(Order order) {
        if (order.getStatus() == OrderStatus.COMPLETED) {
            return;
        }
        if (order.getStatus() != OrderStatus.CONFIRMED
                && order.getStatus() != OrderStatus.SHIPPING) {
            log.info("Ignoring DELIVERED for order {} in status {}",
                    order.getOrderId(), order.getStatus());
            return;
        }
        Payment payment = paymentRepository.findByOrder_OrderId(order.getOrderId()).orElse(null);
        if (!isShippable(payment)) {
            log.warn("Ignoring DELIVERED for unpaid order {}", order.getOrderId());
            return;
        }
        if (order.getStatus() == OrderStatus.CONFIRMED) {
            order.setStatus(OrderStatus.SHIPPING);
            orderLifecycleService.recordShipmentStatus(order, payment, Duration.ofSeconds(10));
            return;
        }
        if (!orderLifecycleService.canCompleteGhnDeliveryNow(order)) {
            return;
        }
        order.setStatus(OrderStatus.COMPLETED);
        orderLifecycleService.recordShipmentStatus(order, payment);
    }

    private void cancelFromGhn(Order order, boolean allowFromCompleted) {
        if (order.getStatus() == OrderStatus.REFUND_REQUESTED
                || order.getStatus() == OrderStatus.REFUNDED) {
            return;
        }
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return;
        }
        if (order.getStatus() == OrderStatus.COMPLETED && !allowFromCompleted) {
            return;
        }
        if (allowFromCompleted && order.getStatus() == OrderStatus.PENDING) {
            return;
        }
        cancel(order);
    }

    private void cancel(Order order) {
        order.setStatus(OrderStatus.CANCELLED);
        order.setGhnCompletionDueAt(null);
        restock(order);
        failPendingPayment(order.getOrderId());
    }

    private Payment requireShippablePayment(String orderId) {
        Payment payment = paymentRepository.findByOrder_OrderId(orderId).orElse(null);
        if (payment == null) {
            throw new InvalidOrderStateException("order is not paid: no payment");
        }
        if (!isShippable(payment)) {
            throw new InvalidOrderStateException("order is not paid: " + payment.getStatus());
        }
        return payment;
    }

    private boolean isShippable(Payment payment) {
        return payment != null
                && (payment.getMethod() == PaymentMethod.COD
                        || payment.getStatus() == PaymentStatus.CONFIRMED);
    }

    private void mergeShipAddress(Order order, ShipOrderRequest request) {
        if (request == null) {
            return;
        }
        if (StringUtils.hasText(request.address())) {
            order.setAddress(request.address().trim());
        }
        if (StringUtils.hasText(request.province())) {
            order.setShippingProvince(request.province().trim());
        }
        if (StringUtils.hasText(request.ward())) {
            order.setShippingWard(request.ward().trim());
        }
    }

    private int vnd(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new InvalidOrderStateException("invalid VND amount: " + amount);
        }
        try {
            return amount.setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (ArithmeticException ex) {
            throw new InvalidOrderStateException(amount + " is out of range");
        }
    }

    private GhnCreateOrderRequest buildGhnRequest(Order order, Payment payment,
            List<OrderItem> items, int weight) {
        // shortcut: fixed parcel size and 500 g per unit; add per-variant dimensions when the catalog supports them.
        List<GhnCreateOrderRequest.Item> ghnItems = items.stream()
                .map(item -> new GhnCreateOrderRequest.Item(
                        item.getVariant().getProduct().getName(),
                        item.getVariant().getVariantId(),
                        item.getQuantity(),
                        vnd(item.getUnitPrice())))
                .toList();
        return new GhnCreateOrderRequest(
                1,
                "CHOXEMHANGKHONGTHU",
                order.getOrderId(),
                order.getRecipientName(),
                order.getPhone(),
                order.getAddress(),
                order.getShippingWard(),
                order.getShippingProvince(),
                true,
                content(items),
                weight,
                20,
                20,
                10,
                2,
                payment.getMethod() == PaymentMethod.COD ? vnd(order.getTotal()) : 0,
                ghnItems);
    }

    private String content(List<OrderItem> items) {
        return items.stream()
                .map(item -> item.getVariant().getProduct().getName() + " x" + item.getQuantity())
                .collect(Collectors.joining(", "));
    }

    private void restock(Order order) {
        for (OrderItem item : orderItemRepository.findByOrder_OrderId(order.getOrderId())) {
            variantRepository.incrementStock(item.getVariant().getId(), item.getQuantity());
        }
    }

    private void failPendingPayment(String orderId) {
        paymentRepository.findByOrder_OrderId(orderId)
                .filter(payment -> payment.getStatus() == PaymentStatus.PENDING)
                .ifPresent(payment -> paymentRepository.settle(payment.getPaymentId(),
                        PaymentStatus.PENDING, PaymentStatus.FAILED, null, Instant.now()));
    }
}
