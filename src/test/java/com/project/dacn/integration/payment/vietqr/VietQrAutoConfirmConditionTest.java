package com.project.dacn.integration.payment.vietqr;

import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.OrderLifecycleService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class VietQrAutoConfirmConditionTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(PaymentRepository.class, () -> mock(PaymentRepository.class))
            .withBean(VietQrWebhookService.class, () -> mock(VietQrWebhookService.class))
            .withInitializer(ctx -> ctx.getBeanFactory().registerSingleton(
                    "lifecycle", mock(OrderLifecycleService.class)))
            .withUserConfiguration(VietQrAutoConfirmService.class);

    @Test
    void disabledByDefault() {
        context.run(ctx -> assertThat(ctx).doesNotHaveBean(VietQrAutoConfirmService.class));
    }

    @Test
    void enabledUnderProdProfile() {
        context.withPropertyValues("spring.profiles.active=prod", "payment.vietqr.auto-confirm-enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(VietQrAutoConfirmService.class));
    }
}
