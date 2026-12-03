package com.project.dacn;

import com.project.dacn.common.constant.*;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.entity.auth.*;
import com.project.dacn.entity.catalog.*;
import com.project.dacn.entity.identity.Customer;
import com.project.dacn.entity.order.*;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.integration.payment.PaymentSettlementService;
import com.project.dacn.integration.payment.vietqr.VietQrWebhookService;
import com.project.dacn.integration.shipping.ghn.GhnClient;
import com.project.dacn.repository.auth.*;
import com.project.dacn.repository.catalog.*;
import com.project.dacn.repository.identity.CustomerRepository;
import com.project.dacn.repository.order.*;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@ActiveProfiles("test")
@Import({StaffOrderPersistenceTest.MapperConfig.class, OrderService.class,
        OrderResponseAssembler.class, VietQrWebhookService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class VietQrWebhookConcurrencyTest {
    @MockitoBean GhnClient ghn;
    @MockitoBean PaymentSettlementService settlement;
    @MockitoBean OrderLifecycleService lifecycle;
    @Autowired VietQrWebhookService webhook;
    @Autowired RoleRepository roles;
    @Autowired UserRepository users;
    @Autowired CustomerRepository customers;
    @Autowired ProductRepository products;
    @Autowired VariantRepository variants;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository items;
    @MockitoSpyBean PaymentRepository payments;

    private String seed() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var role = roles.save(Role.builder().code("r" + suffix).name("R").build());
        var user = users.save(User.builder().email(suffix + "@test.invalid").passwordHash("h").role(role).build());
        var customer = customers.save(Customer.builder().user(user).name("C").phone("090").build());
        var product = products.save(Product.builder().name("P " + suffix).description("d").build());
        var variant = variants.save(Variant.builder().product(product).sku(suffix)
                .price(BigDecimal.TEN).stock(3).build());
        var order = orders.saveAndFlush(Order.builder().customer(customer).status(OrderStatus.CONFIRMED)
                .total(BigDecimal.TEN).address("addr").recipientName("C").phone("090")
                .shippingProvince("Province").shippingWard("Ward").build());
        items.saveAndFlush(OrderItem.builder().order(order).variant(variant).quantity(1)
                .unitPrice(BigDecimal.TEN).build());
        payments.saveAndFlush(Payment.builder().order(order).method(PaymentMethod.VIETQR)
                .status(PaymentStatus.CONFIRMED).amount(BigDecimal.TEN).build());
        when(settlement.settle(eq(order.getOrderId()), any(), eq(true), anyString()))
                .thenReturn(PaymentSettlementService.Result.ALREADY_SETTLED);
        when(ghn.createOrder(any())).thenReturn(new GhnClient.CreatedOrder("GHN-" + suffix, BigDecimal.ZERO));
        return order.getOrderId();
    }

    @Test
    void sequentialCallbacksBookOnceAndReportAlreadyBooked() {
        String id = seed();
        assertThat(webhook.handle(new VietQrWebhookRequest(id, BigDecimal.TEN, "TX1")).shipment()).isEqualTo("CREATED");
        assertThat(webhook.handle(new VietQrWebhookRequest(id, BigDecimal.TEN, "TX2")).shipment()).isEqualTo("ALREADY_BOOKED");
        verify(ghn, times(1)).createOrder(any());
    }

    @Test
    void concurrentCallbacksCreateAtMostOneShipment() throws Exception {
        String id = seed();
        var start = new CountDownLatch(1);
        var bothRead = new CountDownLatch(2);
        var readCount = ThreadLocal.withInitial(() -> 0);
        var initialPayment = payments.findWithOrderByOrder_OrderId(id);
        assertThat(initialPayment.orElseThrow().getOrder().getGhnOrderCode()).isNull();
        doAnswer(invocation -> {
            int count = readCount.get() + 1;
            readCount.set(count);
            if (count == 2) {
                bothRead.countDown();
                if (!bothRead.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("Both callbacks must read before booking");
                }
            }
            return initialPayment;
        }).when(payments).findWithOrderByOrder_OrderId(id);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<VietQrWebhookService.Result> call = () -> {
                start.await();
                return webhook.handle(new VietQrWebhookRequest(id, BigDecimal.TEN, "TX1"));
            };
            var first = pool.submit(call);
            var second = pool.submit(call);
            start.countDown();
            assertThat(java.util.List.of(first.get(15, TimeUnit.SECONDS).shipment(),
                    second.get(15, TimeUnit.SECONDS).shipment()))
                    .containsExactlyInAnyOrder("CREATED", "ALREADY_BOOKED");
            verify(ghn, times(1)).createOrder(any());
            assertThat(orders.findByOrderId(id).orElseThrow().getGhnOrderCode()).isNotBlank();
        } finally {
            pool.shutdownNow();
        }
    }
}
