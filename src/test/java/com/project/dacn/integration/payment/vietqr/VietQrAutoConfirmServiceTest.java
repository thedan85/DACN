package com.project.dacn.integration.payment.vietqr;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.entity.order.Order;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.OrderLifecycleService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

class VietQrAutoConfirmServiceTest {
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final VietQrWebhookService webhook = mock(VietQrWebhookService.class);
    private final OrderLifecycleService lifecycle = mock(OrderLifecycleService.class);
    private final Executor direct = Runnable::run;
    private final VietQrAutoConfirmService job =
            new VietQrAutoConfirmService(payments, webhook, lifecycle, 2, true, direct);

    private Payment candidate(String id) {
        return Payment.builder().method(PaymentMethod.VIETQR).status(PaymentStatus.PENDING)
                .amount(BigDecimal.TEN).createdAt(Instant.now().minusSeconds(10))
                .order(Order.builder().orderId(id).status(OrderStatus.PENDING).build()).build();
    }

    @Test
    void confirmsUsingSharedWebhookAndCompletesOnlyBooked() {
        Payment payment = candidate("ORD_1");
        when(payments.findAutoConfirmCandidates(any(), any())).thenReturn(List.of(payment));
        when(payments.findWithOrderByOrder_OrderId("ORD_1")).thenReturn(Optional.of(payment));
        when(webhook.handle(any(), eq(true))).thenReturn(new VietQrWebhookService.Result("CONFIRMED", "CREATED", "GHN", ""));
        job.tick();
        verify(webhook).handle(new VietQrWebhookRequest("ORD_1", BigDecimal.TEN, "AUTO_DEMO_ORD_1"), true);
        verify(lifecycle).completeAutoDemo("ORD_1");
    }

    @Test
    void skipsTooYoungOrIneligibleAndDoesNotCompleteFailure() {
        Payment young = candidate("YOUNG");
        young.setCreatedAt(Instant.now());
        Payment refunded = candidate("REFUNDED");
        refunded.setStatus(PaymentStatus.REFUND_REQUIRED);
        Payment failed = candidate("FAILED");
        when(payments.findAutoConfirmCandidates(any(), any())).thenReturn(List.of(young, refunded, failed));
        when(payments.findWithOrderByOrder_OrderId(anyString()))
                .thenAnswer(inv -> Optional.of(switch (inv.getArgument(0, String.class)) {
                    case "YOUNG" -> young;
                    case "REFUNDED" -> refunded;
                    default -> failed;
                }));
        when(webhook.handle(any(), eq(true))).thenReturn(new VietQrWebhookService.Result("CONFIRMED", "FAILED", null, ""));
        job.tick();
        verify(webhook, times(1)).handle(any(), eq(true));
        verifyNoInteractions(lifecycle);
    }

    @Test
    void oneFailureDoesNotStopOthersAndCompletionCanBeDisabled() {
        var noCompletion = new VietQrAutoConfirmService(payments, webhook, lifecycle, 2, false, direct);
        Payment first = candidate("FIRST");
        Payment second = candidate("SECOND");
        when(payments.findAutoConfirmCandidates(any(), any())).thenReturn(List.of(first, second));
        when(payments.findWithOrderByOrder_OrderId("FIRST")).thenReturn(Optional.of(first));
        when(payments.findWithOrderByOrder_OrderId("SECOND")).thenReturn(Optional.of(second));
        when(webhook.handle(any(), eq(true))).thenThrow(new IllegalStateException())
                .thenReturn(new VietQrWebhookService.Result("CONFIRMED", "ALREADY_BOOKED", "GHN", ""));
        noCompletion.tick();
        verify(webhook, times(2)).handle(any(), eq(true));
        verifyNoInteractions(lifecycle);
    }

    @Test
    void slowBookingDoesNotBlockAnotherOrderOrAllowDuplicateConcurrentWork() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondFinished = new CountDownLatch(1);
        try {
            var async = new VietQrAutoConfirmService(payments, webhook, lifecycle, 2, false, pool);
            Payment first = candidate("FIRST");
            Payment second = candidate("SECOND");
            when(payments.findAutoConfirmCandidates(any(), any())).thenReturn(List.of(first, second));
            when(payments.findWithOrderByOrder_OrderId("FIRST")).thenReturn(Optional.of(first));
            when(payments.findWithOrderByOrder_OrderId("SECOND")).thenReturn(Optional.of(second));
            when(webhook.handle(any(), eq(true))).thenAnswer(inv -> {
                VietQrWebhookRequest request = inv.getArgument(0);
                if (request.orderId().equals("FIRST")) {
                    started.countDown();
                    assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
                } else {
                    secondFinished.countDown();
                }
                return new VietQrWebhookService.Result("CONFIRMED", "CREATED", "GHN", "");
            });
            async.tick();
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(secondFinished.await(5, TimeUnit.SECONDS)).isTrue();
            async.tick();
            verify(webhook, times(1)).handle(argThat(request -> request.orderId().equals("FIRST")), eq(true));
        } finally {
            release.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
