package com.project.dacn;

import com.project.dacn.integration.shipping.ghn.GhnAutoAdvanceService;
import com.project.dacn.service.order.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class GhnAutoAdvanceConditionTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean("ghnReconciliationScheduler", TaskScheduler.class, () -> mock(TaskScheduler.class))
            .withBean(OrderService.class, () -> mock(OrderService.class))
            .withUserConfiguration(GhnAutoAdvanceService.class);

    @Test
    void disabledByDefault() {
        context.run(ctx -> assertThat(ctx).doesNotHaveBean(GhnAutoAdvanceService.class));
    }

    @Test
    void explicitlyEnabled() {
        context.withPropertyValues("ghn.auto-advance.enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(GhnAutoAdvanceService.class));
    }
}
