package com.project.dacn.integration.shipping.ghn;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.time.DatabaseClock;
import com.project.dacn.entity.order.Order;
import com.project.dacn.repository.order.OrderRepository;
import com.project.dacn.service.order.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** Completes GHN deliveries whose customer-visible shipping window has elapsed. */
@Component
@Profile("!test")
@RequiredArgsConstructor
@Slf4j
public class GhnDeliveryCompletionWorker {

    private static final int BATCH_SIZE = 100;

    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final DatabaseClock clock;

    @Scheduled(fixedDelay = 1000)
    public void completeDueDeliveries() {
        List<Order> due = orderRepository
                .findByStatusAndGhnCompletionDueAtLessThanEqualAndGhnOrderCodeIsNotNullOrderByIdAsc(
                        OrderStatus.SHIPPING, clock.now(), PageRequest.of(0, BATCH_SIZE));
        for (Order order : due) {
            try {
                orderService.applyGhnEvent(order.getGhnOrderCode(), order.getOrderId(),
                        GhnStatusMapper.Event.DELIVERED);
            } catch (RuntimeException error) {
                log.warn("GHN delivery completion failed order={} failure={}",
                        order.getOrderId(), error.getClass().getSimpleName());
            }
        }
    }
}
