package com.project.dacn.integration.payment.vietqr;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.payment.PaymentSettlementService;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class VietQrWebhookService {
    private final PaymentRepository payments;
    private final PaymentSettlementService settlement;
    private final OrderService orders;

    public record Result(String payment, String shipment, String ghnOrderCode, String message) {}

    public Result handle(VietQrWebhookRequest request) {
        return handle(request, false);
    }

    /** Internal demo callers use the same webhook flow with guarded simulated settlement. */
    public Result handle(VietQrWebhookRequest request, boolean demo) {
        if (request == null || request.orderId() == null || request.orderId().isBlank()
                || request.amount() == null || request.transactionId() == null || request.transactionId().isBlank()) {
            throw new IllegalArgumentException("orderId, amount and transactionId are required");
        }
        Payment payment = load(request.orderId());
        if (payment.getMethod() != PaymentMethod.VIETQR) {
            throw new InvalidOrderStateException("payment method is not VIETQR");
        }
        var result = demo
                ? settlement.settleDemo(request.orderId(), request.amount(), request.transactionId())
                : settlement.settle(request.orderId(), request.amount(), true, request.transactionId());
        if (result == PaymentSettlementService.Result.NOT_FOUND) {
            throw new ResourceNotFoundException("payment not found");
        }
        if (result == PaymentSettlementService.Result.AMOUNT_MISMATCH) {
            throw new InvalidOrderStateException("payment amount mismatch");
        }
        payment = load(request.orderId());
        var order = payment.getOrder();
        String status = payment.getStatus().name();
        if (payment.getStatus() != PaymentStatus.CONFIRMED) {
            return new Result(status, "SKIPPED", order.getGhnOrderCode(), "Payment or order is not eligible for shipping");
        }
        if (order.getGhnOrderCode() != null) {
            return new Result(status, "ALREADY_BOOKED", order.getGhnOrderCode(), "Shipment already booked");
        }
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            return new Result(status, "SKIPPED", null, "Payment or order is not eligible for shipping");
        }
        try {
            var booked = orders.shipOrderWithOutcome(request.orderId(), null);
            return new Result(status, booked.alreadyBooked() ? "ALREADY_BOOKED" : "CREATED",
                    booked.order().ghnOrderCode(),
                    booked.alreadyBooked() ? "Shipment already booked" : "Shipment booked");
        } catch (RuntimeException ex) {
            log.warn("Shipment booking failed for order {}: {}", request.orderId(), ex.getClass().getSimpleName());
            return new Result(status, "FAILED", null, "Payment confirmed; shipment booking failed");
        }
    }

    private Payment load(String orderId) {
        return payments.findWithOrderByOrder_OrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("payment not found"));
    }
}
