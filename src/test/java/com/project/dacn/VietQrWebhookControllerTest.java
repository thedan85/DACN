package com.project.dacn;

import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.integration.payment.vietqr.VietQrProperties;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookController;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookService;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class VietQrWebhookControllerTest {
    @Test
    void rejectsMissingSecretAndInvalidToken() {
        var properties = new VietQrProperties();
        var service = mock(VietQrWebhookService.class);
        var controller = new VietQrWebhookController(service, properties);
        var body = new VietQrWebhookRequest("ORD_1", BigDecimal.TEN, "TX_1");
        assertThat(controller.handle("token", body).getStatusCode().value()).isEqualTo(503);
        properties.setWebhookSecret("secret");
        assertThat(controller.handle("wrong", body).getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(service);
    }
}
