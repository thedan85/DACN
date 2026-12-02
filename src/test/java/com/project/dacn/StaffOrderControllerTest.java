package com.project.dacn;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.common.constant.RefundRequestStatus;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.response.PageResponse;
import com.project.dacn.controller.order.StaffOrderController;
import com.project.dacn.dto.request.order.StaffOrderStatusUpdateRequest;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.dto.response.order.RefundResponse;
import com.project.dacn.dto.response.payment.PaymentResponse;
import com.project.dacn.integration.shipping.ShippingException;
import com.project.dacn.repository.auth.UserRepository;
import com.project.dacn.security.CustomUserDetailsService;
import com.project.dacn.security.JwtService;
import com.project.dacn.service.order.OrderService;
import com.project.dacn.service.payment.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(StaffOrderController.class)
@AutoConfigureMockMvc(addFilters = false)
class StaffOrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderService service;

    @MockitoBean
    private PaymentService paymentService;

    // JwtAuthenticationFilter is a Filter, so the slice instantiates it even with
    // addFilters = false; these mocks satisfy its constructor.
    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void listReturnsFilteredOrders() throws Exception {
        when(service.listForStaff(OrderStatus.PENDING, null, PageRequest.of(0, 20)))
                .thenReturn(new PageResponse<>(List.of(order(OrderStatus.PENDING)), 0, 20, 1, 1));

        mockMvc.perform(get("/api/v1/staff/orders")
                        .param("status", "PENDING")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].orderId").value("ORD_1"))
                .andExpect(jsonPath("$.data.content[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data.content[0]").value(hasKey("paymentExpiresAt")))
                .andExpect(jsonPath("$.data.content[0]").value(hasKey("cancellationReason")))
                .andExpect(jsonPath("$.data.content[0].paymentExpiresAt").value(nullValue()))
                .andExpect(jsonPath("$.data.content[0].cancellationReason").value(nullValue()));
    }

    @Test
    void listPassesSearchTerm() throws Exception {
        when(service.listForStaff(null, "swagger", PageRequest.of(0, 20)))
                .thenReturn(new PageResponse<>(List.of(order(OrderStatus.PENDING)), 0, 20, 1, 1));

        mockMvc.perform(get("/api/v1/staff/orders")
                        .param("q", "swagger")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk());

        verify(service).listForStaff(null, "swagger", PageRequest.of(0, 20));
    }

    @Test
    void patchUpdatesOrderStatus() throws Exception {
        when(service.updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CONFIRMED)))
                .thenReturn(order(OrderStatus.CONFIRMED));

        mockMvc.perform(patch("/api/v1/staff/orders/ORD_1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CONFIRMED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));

        verify(service).updateStatusByStaff("ORD_1",
                new StaffOrderStatusUpdateRequest(OrderStatus.CONFIRMED));
    }

    @Test
    void confirmVietQrPaymentReturnsSettledPayment() throws Exception {
        when(paymentService.confirmVietQrPayment("ORD_1")).thenReturn(new PaymentResponse(
                "PAY_1", "ORD_1", PaymentMethod.VIETQR, PaymentStatus.CONFIRMED,
                new BigDecimal("8000.00"), null, null, null, null));

        mockMvc.perform(post("/api/v1/staff/orders/ORD_1/payment/confirm"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.method").value("VIETQR"))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));
    }

    @Test
    void shipReturnsUpdatedOrder() throws Exception {
        when(service.shipOrder("ORD_1", null)).thenReturn(order(OrderStatus.CONFIRMED));
        mockMvc.perform(post("/api/v1/staff/orders/ORD_1/ship"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value("ORD_1"));
    }

    @Test
    void shipReturns502WhenGhnFails() throws Exception {
        when(service.shipOrder("ORD_1", null)).thenThrow(new ShippingException("GHN: bad ward"));
        mockMvc.perform(post("/api/v1/staff/orders/ORD_1/ship"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("Shipping provider unavailable"));
    }

    @Test
    void acceptRefundReturnsRefundedOrder() throws Exception {
        when(service.acceptRefund("ORD_1")).thenReturn(refundOrder(OrderStatus.REFUNDED,
                RefundRequestStatus.APPROVED));

        mockMvc.perform(post("/api/v1/staff/orders/ORD_1/refund/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REFUNDED"))
                .andExpect(jsonPath("$.data.refund.status").value("APPROVED"));

        verify(service).acceptRefund("ORD_1");
    }

    @Test
    void rejectRefundReturnsCompletedOrder() throws Exception {
        when(service.rejectRefund("ORD_1")).thenReturn(refundOrder(OrderStatus.COMPLETED,
                RefundRequestStatus.REJECTED));

        mockMvc.perform(post("/api/v1/staff/orders/ORD_1/refund/reject"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.refund.status").value("REJECTED"));

        verify(service).rejectRefund("ORD_1");
    }

    @Test
    void acceptRefundReturnsNotFoundWhenOrderIsMissing() throws Exception {
        when(service.acceptRefund("ORD_1"))
                .thenThrow(new ResourceNotFoundException("order not found: ORD_1"));

        mockMvc.perform(post("/api/v1/staff/orders/ORD_1/refund/accept"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    private OrderResponse refundOrder(OrderStatus status, RefundRequestStatus refundStatus) {
        RefundResponse refund = new RefundResponse("RFD_ORD_1", refundStatus,
                "Two fish arrived dead.", Instant.parse("2026-12-01T10:00:00Z"),
                Instant.parse("2026-12-01T11:00:00Z"));
        return new OrderResponse("ORD_1", "CUS_1", "Jane", status,
                new BigDecimal("8000.00"), "addr", "Jane", "090", null, null, null, List.of(),
                null, null, null, null, null, refund);
    }

    private OrderResponse order(OrderStatus status) {
        return new OrderResponse("ORD_1", "CUS_1", "Jane", status,
                new BigDecimal("8000.00"), "addr", "Jane", "090", null, null, null, List.of(),
                null, null, null, null, null, null);
    }
}
