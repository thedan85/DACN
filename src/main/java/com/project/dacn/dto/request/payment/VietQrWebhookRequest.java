package com.project.dacn.dto.request.payment;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public record VietQrWebhookRequest(@NotBlank String orderId, @NotNull BigDecimal amount,
                                   @NotBlank String transactionId) {}
