package com.project.dacn.controller.order;

import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.response.ApiResponse;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookService;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.security.Permissions;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@Profile("dev")
@RequiredArgsConstructor
@RequestMapping("/api/v1/staff/orders")
public class DevPaymentSimulatorController {
    private final PaymentRepository payments;
    private final VietQrWebhookService service;

    @PostMapping("/{orderId}/payment/simulate")
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_UPDATE + "')")
    public ApiResponse<VietQrWebhookService.Result> simulate(@PathVariable String orderId) {
        var payment = payments.findByOrder_OrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("payment not found"));
        if (payment.getMethod() != PaymentMethod.VIETQR) {
            throw new InvalidOrderStateException("payment method is not VIETQR");
        }
        return ApiResponse.ok(service.handle(new VietQrWebhookRequest(
                orderId, payment.getAmount(), "SIMULATED_" + UUID.randomUUID())));
    }
}
