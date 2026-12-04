package com.project.dacn.integration.shipping.ghn;

import com.project.dacn.service.order.OrderService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * Advances a booked GHN shipment through a simulated lifecycle when the real
 * sandbox does not move on its own. It uses the same event path as a webhook,
 * so ordering, notifications and idempotency stay identical.
 */
@Service
@Profile("!test")
@ConditionalOnProperty(name = "ghn.auto-advance.enabled", havingValue = "true")
public class GhnAutoAdvanceService {

    // Long enough for the notification relay, realtime signal and a browser
    // refetch to show each state before the next one lands.
    private static final Duration STEP = Duration.ofSeconds(10);

    private final TaskScheduler scheduler;
    private final OrderService orderService;

    public GhnAutoAdvanceService(
            @Qualifier("ghnReconciliationScheduler") TaskScheduler scheduler,
            @Lazy OrderService orderService) {
        this.scheduler = scheduler;
        this.orderService = orderService;
    }

    public void schedule(String orderId, String ghnOrderCode) {
        Instant now = Instant.now();
        scheduler.schedule(
                () -> orderService.applyGhnEvent(ghnOrderCode, orderId, GhnStatusMapper.Event.SHIPPING),
                now.plus(STEP));
        scheduler.schedule(
                () -> orderService.applyGhnEvent(ghnOrderCode, orderId, GhnStatusMapper.Event.DELIVERED),
                now.plus(STEP.multipliedBy(3)));
    }
}
