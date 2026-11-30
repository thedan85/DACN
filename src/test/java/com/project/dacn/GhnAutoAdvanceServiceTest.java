package com.project.dacn;

import com.project.dacn.integration.shipping.ghn.GhnAutoAdvanceService;
import com.project.dacn.integration.shipping.ghn.GhnStatusMapper.Event;
import com.project.dacn.service.order.OrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GhnAutoAdvanceServiceTest {

    @Mock
    TaskScheduler scheduler;

    @Mock
    OrderService orderService;

    @Test
    void schedulesShippingAtTenSecondsAndDeliveredAtThirtySeconds() {
        @SuppressWarnings("unchecked")
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        org.mockito.Mockito.doReturn(future).when(scheduler)
                .schedule(any(Runnable.class), any(Instant.class));
        var service = new GhnAutoAdvanceService(scheduler, orderService);
        Instant before = Instant.now();

        service.schedule("ORD_1", "GHN-1");

        ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Instant> times = ArgumentCaptor.forClass(Instant.class);
        verify(scheduler, org.mockito.Mockito.times(2)).schedule(tasks.capture(), times.capture());
        assertThat(times.getAllValues()).hasSize(2);
        assertThat(Duration.between(before, times.getAllValues().get(0)))
                .isGreaterThan(Duration.ofSeconds(9)).isLessThan(Duration.ofSeconds(12));
        assertThat(Duration.between(times.getAllValues().get(0), times.getAllValues().get(1)))
                .isEqualTo(Duration.ofSeconds(20));

        List<Runnable> scheduled = tasks.getAllValues();
        scheduled.get(0).run();
        scheduled.get(1).run();
        verify(orderService).applyGhnEvent("GHN-1", "ORD_1", Event.SHIPPING);
        verify(orderService).applyGhnEvent("GHN-1", "ORD_1", Event.DELIVERED);
    }
}
