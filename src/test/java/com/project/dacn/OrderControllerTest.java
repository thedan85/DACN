package com.project.dacn;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.RefundRequestStatus;
import com.project.dacn.common.response.PageResponse;
import com.project.dacn.controller.order.OrderController;
import com.project.dacn.dto.response.order.OrderItemResponse;
import com.project.dacn.dto.response.order.OrderResponse;
import com.project.dacn.dto.response.order.RefundResponse;
import com.project.dacn.security.CustomerIdentity;
import com.project.dacn.security.JwtAuthenticationFilter;
import com.project.dacn.service.order.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = OrderController.class,
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE, classes = JwtAuthenticationFilter.class))
@AutoConfigureMockMvc(addFilters = false)
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderService service;

    @MockitoBean
    private CustomerIdentity identity;

    private OrderResponse order() {
        return new OrderResponse("ORD_1", "CUS_1", "Jane", OrderStatus.PENDING,
                new BigDecimal("8000.00"), "addr", "Jane", "090", null, null, null, List.of(),
                null, null, null, null, null, null);
    }

    private OrderResponse orderWithItem() {
        OrderItemResponse item = new OrderItemResponse("ORD_1", "VAR_1", "SKU-1", 1,
                new BigDecimal("8000.00"), null, null, null, List.of());
        return new OrderResponse("ORD_1", "CUS_1", "Jane", OrderStatus.PENDING,
                new BigDecimal("8000.00"), "addr", "Jane", "090", null, null, null,
                List.of(item), null, null, null, null, null, null);
    }

    @Test
    void listReturnsCustomerOrders() throws Exception {
        when(identity.requireCustomerId(any())).thenReturn(1L);
        when(service.list(eq(1L), eq(null), eq(null), eq(null), any(Pageable.class)))
                .thenReturn(new PageResponse<>(List.of(order()), 0, 20, 1, 1));

        mockMvc.perform(get("/api/v1/orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].orderId").value("ORD_1"))
                .andExpect(jsonPath("$.data.content[0].customerId").value("CUS_1"));
    }

    @Test
    void listPassesCustomerFilters() throws Exception {
        when(identity.requireCustomerId(any())).thenReturn(1L);
        Instant cutoff = Instant.parse("2026-01-01T00:00:00Z");
        when(service.list(eq(1L), eq(OrderStatus.CONFIRMED), eq("ORD"), eq(cutoff),
                any(Pageable.class)))
                .thenReturn(new PageResponse<>(List.of(order()), 1, 10, 11, 2));

        mockMvc.perform(get("/api/v1/orders")
                        .param("status", "CONFIRMED")
                        .param("q", "ORD")
                        .param("createdAfter", "2026-01-01T00:00:00Z")
                        .param("page", "1").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].orderId").value("ORD_1"))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.totalElements").value(11));
    }

    @Test
    void listRejectsMalformedFilters() throws Exception {
        mockMvc.perform(get("/api/v1/orders").param("status", "INVALID"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/orders").param("createdAfter", "not-a-date"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getReturnsOrder() throws Exception {
        when(identity.requireCustomerId(any())).thenReturn(1L);
        when(service.get(1L, "ORD_1")).thenReturn(order());

        mockMvc.perform(get("/api/v1/orders/ORD_1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(8000.00))
                .andExpect(jsonPath("$.data").value(hasKey("paymentExpiresAt")))
                .andExpect(jsonPath("$.data").value(hasKey("cancellationReason")))
                .andExpect(jsonPath("$.data.paymentExpiresAt").value(nullValue()))
                .andExpect(jsonPath("$.data.cancellationReason").value(nullValue()));
    }

    @Test
    void orderExposesBusinessIdsOnly() throws Exception {
        when(identity.requireCustomerId(any())).thenReturn(1L);
        when(service.get(1L, "ORD_1")).thenReturn(orderWithItem());

        mockMvc.perform(get("/api/v1/orders/ORD_1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customerId").value("CUS_1"))
                .andExpect(jsonPath("$.data.items[0].orderItemId").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].variantId").value("VAR_1"));
    }

    @Test
    void requestRefundPassesCustomerAndReason() throws Exception {
        when(identity.requireCustomerId(any())).thenReturn(1L);
        when(service.requestRefund(1L, "ORD_1", "Two fish arrived dead."))
                .thenReturn(refundedOrder());

        mockMvc.perform(post("/api/v1/orders/ORD_1/refund")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Two fish arrived dead.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REFUND_REQUESTED"))
                .andExpect(jsonPath("$.data.refund.reason").value("Two fish arrived dead."));

        verify(service).requestRefund(1L, "ORD_1", "Two fish arrived dead.");
    }

    @Test
    void requestRefundRejectsBlankReason() throws Exception {
        mockMvc.perform(post("/api/v1/orders/ORD_1/refund")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void requestRefundDoesNotTrimBeforeDelegating() throws Exception {
        when(identity.requireCustomerId(any())).thenReturn(1L);
        String padded = "  Two fish arrived dead.  ";
        when(service.requestRefund(1L, "ORD_1", padded)).thenReturn(refundedOrder());

        mockMvc.perform(post("/api/v1/orders/ORD_1/refund")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"  Two fish arrived dead.  \"}"))
                .andExpect(status().isOk());

        verify(service).requestRefund(1L, "ORD_1", padded);
    }

    private OrderResponse refundedOrder() {
        RefundResponse refund = new RefundResponse("RFD_ORD_1", RefundRequestStatus.PENDING,
                "Two fish arrived dead.", Instant.parse("2026-12-01T10:00:00Z"), null);
        return new OrderResponse("ORD_1", "CUS_1", "Jane", OrderStatus.REFUND_REQUESTED,
                new BigDecimal("8000.00"), "addr", "Jane", "090", null, null, null, List.of(),
                null, null, null, null, null, refund);
    }
}
