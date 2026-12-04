package com.project.dacn.integration.payment.vietqr;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.common.constant.PaymentMethod;
import com.project.dacn.common.constant.PaymentStatus;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import com.project.dacn.entity.payment.Payment;
import com.project.dacn.repository.payment.PaymentRepository;
import com.project.dacn.service.order.OrderLifecycleService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Explicitly simulated payment confirmation; never verifies a bank transfer. */
@Service
@Slf4j
@ConditionalOnProperty(name = "payment.vietqr.auto-confirm-enabled", havingValue = "true")
public class VietQrAutoConfirmService {
    private final PaymentRepository payments;
    private final VietQrWebhookService webhook;
    private final OrderLifecycleService lifecycle;
    private final long delaySeconds;
    private final boolean completeAfterShip;
    private final Executor executor;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    @Autowired
    public VietQrAutoConfirmService(PaymentRepository payments, VietQrWebhookService webhook,
            OrderLifecycleService lifecycle,
            @Value("${payment.vietqr.auto-confirm-delay-seconds:2}") long delaySeconds,
            @Value("${payment.vietqr.auto-complete-after-ship:true}") boolean completeAfterShip) {
        this(payments, webhook, lifecycle, delaySeconds, completeAfterShip,
                new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(100),
                        new ThreadPoolExecutor.AbortPolicy()));
        log.warn("VietQR auto-confirm is enabled: payments are simulated and no bank transfer is verified.");
    }

    VietQrAutoConfirmService(PaymentRepository payments, VietQrWebhookService webhook,
            OrderLifecycleService lifecycle, long delaySeconds, boolean completeAfterShip, Executor executor) {
        this.payments = payments;
        this.webhook = webhook;
        this.lifecycle = lifecycle;
        this.delaySeconds = Math.max(2, delaySeconds);
        this.completeAfterShip = completeAfterShip;
        this.executor = executor;
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        for (Payment candidate : payments.findAutoConfirmCandidates(
                Instant.now().minusSeconds(delaySeconds), PageRequest.of(0, 100))) {
            String orderId = candidate.getOrder().getOrderId();
            if (!inFlight.add(orderId)) continue;
            try {
                executor.execute(() -> process(orderId));
            } catch (RejectedExecutionException ex) {
                inFlight.remove(orderId);
                break;
            }
        }
    }

    private void process(String orderId) {
        try {
            Payment payment = payments.findWithOrderByOrder_OrderId(orderId).orElse(null);
            if (payment == null || payment.getMethod() != PaymentMethod.VIETQR
                    || payment.getStatus() != PaymentStatus.PENDING
                    || payment.getOrder().getStatus() != OrderStatus.PENDING
                    || payment.getCreatedAt().isAfter(Instant.now().minusSeconds(delaySeconds))) return;
            var result = webhook.handle(new VietQrWebhookRequest(orderId, payment.getAmount(), "AUTO_DEMO_" + orderId), true);
            if (completeAfterShip && "CONFIRMED".equals(result.payment())
                    && ("CREATED".equals(result.shipment()) || "ALREADY_BOOKED".equals(result.shipment()))) {
                lifecycle.completeAutoDemo(orderId);
            }
        } catch (RuntimeException ex) {
            log.warn("VietQR auto-confirm failed for order {}: {}", orderId, ex.getClass().getSimpleName());
        } finally {
            inFlight.remove(orderId);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (executor instanceof ExecutorService service) service.shutdown();
    }
}
