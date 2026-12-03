package com.project.dacn;

import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.exception.InvalidOrderStateException;
import com.project.dacn.controller.order.DevPaymentSimulatorController;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookService;
import com.project.dacn.repository.payment.PaymentRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Optional;
import org.mockito.ArgumentCaptor;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DevPaymentSimulatorControllerTest {
    @Test
    void rejectsNonVietQrWithoutCallingService() {
        var payments = mock(PaymentRepository.class);
        var service = mock(VietQrWebhookService.class);
        when(payments.findByOrder_OrderId("ORD_1")).thenReturn(
                Optional.of(Payment.builder().method(PaymentMethod.COD).amount(BigDecimal.TEN).build()));
        var controller = new DevPaymentSimulatorController(payments, service);
        assertThatThrownBy(() -> controller.simulate("ORD_1")).isInstanceOf(InvalidOrderStateException.class);
        verifyNoInteractions(service);
    }

    @Test
    void usesStoredAmountAndNonblankSimulationReference() {
        var payments = mock(PaymentRepository.class);
        var service = mock(VietQrWebhookService.class);
        when(payments.findByOrder_OrderId("ORD_1")).thenReturn(
                Optional.of(Payment.builder().method(PaymentMethod.VIETQR).amount(new BigDecimal("12345")).build()));
        new DevPaymentSimulatorController(payments, service).simulate("ORD_1");
        var request = ArgumentCaptor.forClass(VietQrWebhookRequest.class);
        verify(service).handle(request.capture());
        assertThat(request.getValue().orderId()).isEqualTo("ORD_1");
        assertThat(request.getValue().amount()).isEqualByComparingTo("12345");
        assertThat(request.getValue().transactionId()).startsWith("SIMULATED_").isNotBlank();
    }
}
