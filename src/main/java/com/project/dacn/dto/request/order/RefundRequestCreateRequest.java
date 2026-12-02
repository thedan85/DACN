package com.project.dacn.dto.request.order;

import jakarta.validation.constraints.NotBlank;

public record RefundRequestCreateRequest(
        @NotBlank(message = "refund reason is required")
        String reason) {
}
