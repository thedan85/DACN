package com.project.dacn.integration.shipping.ghn;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.time.DatabaseClock;
import com.project.dacn.entity.order.Order;
import com.project.dacn.repository.order.OrderRepository;
import com.project.dacn.service.order.OrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GhnDeliveryCompletionWorkerTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:10Z");

    @Mock OrderRepository orderRepository;
    @Mock OrderService orderService;
    @Mock DatabaseClock clock;

    @Test
    void reappliesDeliveredToDueShippingOrder() {
        Order order = Order.builder().id(1L).status(OrderStatus.SHIPPING).ghnOrderCode("GHN-1").build();
        order.setOrderId("ORD_1");
        when(clock.now()).thenReturn(NOW);
        when(orderRepository
                .findByStatusAndGhnCompletionDueAtLessThanEqualAndGhnOrderCodeIsNotNullOrderByIdAsc(
                        eq(OrderStatus.SHIPPING), eq(NOW), any(Pageable.class)))
                .thenReturn(List.of(order));

        new GhnDeliveryCompletionWorker(orderRepository, orderService, clock).completeDueDeliveries();

        verify(orderService).applyGhnEvent("GHN-1", "ORD_1", GhnStatusMapper.Event.DELIVERED);
    }
}
