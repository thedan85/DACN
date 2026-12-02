package com.project.dacn.controller.order;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.response.ApiResponse;
import com.project.dacn.common.response.PageResponse;
import com.project.dacn.dto.request.order.ShipOrderRequest;
import com.project.dacn.dto.request.order.StaffOrderStatusUpdateRequest;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.dto.response.payment.PaymentResponse;
import com.project.dacn.security.Permissions;
import com.project.dacn.service.order.OrderService;
import com.project.dacn.service.payment.PaymentService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/staff/orders")
@RequiredArgsConstructor
@Tag(name = "staff-orders")
public class StaffOrderController {

    private final OrderService service;
    private final PaymentService paymentService;

    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_READ + "')")
    public ApiResponse<PageResponse<OrderResponse>> list(
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) String q,
            @ParameterObject Pageable pageable) {
        return ApiResponse.ok(service.listForStaff(status, q, pageable));
    }

    /**
     * Accept ({"status":"CONFIRMED"}) or reject ({"status":"CANCELLED"}) a
     * pending order.
     */
    @PatchMapping("/{orderId}/status")
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_UPDATE + "')")
    public ApiResponse<OrderResponse> updateStatus(
            @PathVariable String orderId,
            @Valid @RequestBody StaffOrderStatusUpdateRequest request) {
        return ApiResponse.ok(service.updateStatusByStaff(orderId, request));
    }

    @PostMapping("/{orderId}/payment/confirm")
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_UPDATE + "')")
    public ApiResponse<PaymentResponse> confirmPayment(@PathVariable String orderId) {
        return ApiResponse.ok(paymentService.confirmVietQrPayment(orderId));
    }

    @PostMapping("/{orderId}/ship")
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_UPDATE + "')")
    public ApiResponse<OrderResponse> ship(
            @PathVariable String orderId,
            @RequestBody(required = false) ShipOrderRequest request) {
        return ApiResponse.ok(service.shipOrder(orderId, request));
    }

    @PostMapping("/{orderId}/refund/accept")
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_UPDATE + "')")
    public ApiResponse<OrderResponse> acceptRefund(@PathVariable String orderId) {
        return ApiResponse.ok(service.acceptRefund(orderId));
    }

    @PostMapping("/{orderId}/refund/reject")
    @PreAuthorize("hasAuthority('" + Permissions.ORDER_UPDATE + "')")
    public ApiResponse<OrderResponse> rejectRefund(@PathVariable String orderId) {
        return ApiResponse.ok(service.rejectRefund(orderId));
    }
}
