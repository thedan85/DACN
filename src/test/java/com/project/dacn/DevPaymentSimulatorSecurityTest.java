package com.project.dacn;

import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookService;
import com.project.dacn.integration.shipping.ghn.GhnClient;
import com.project.dacn.repository.payment.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:simulator_security;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop",
        "jwt.secret=test-secret-key-please-change-min-256-bits-hs256-algorithm-requires-this-length"
})
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "test"})
class DevPaymentSimulatorSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean PaymentRepository payments;
    @MockitoBean VietQrWebhookService service;
    @MockitoBean GhnClient ghn;

    @Test
    @WithMockUser(authorities = "order:read")
    void devProfileStillRequiresOrderUpdate() throws Exception {
        mvc.perform(post("/api/v1/staff/orders/ORD_1/payment/simulate"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    @WithMockUser(authorities = "order:update")
    void permittedStaffUsesSharedService() throws Exception {
        when(payments.findByOrder_OrderId("ORD_1")).thenReturn(Optional.of(
                Payment.builder().method(PaymentMethod.VIETQR).amount(BigDecimal.TEN).build()));
        mvc.perform(post("/api/v1/staff/orders/ORD_1/payment/simulate"))
                .andExpect(status().isOk());
        var request = ArgumentCaptor.forClass(com.project.dacn.dto.request.payment.VietQrWebhookRequest.class);
        verify(service).handle(request.capture());
        assertThat(request.getValue().amount()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(request.getValue().transactionId()).startsWith("SIMULATED_");
    }
}
