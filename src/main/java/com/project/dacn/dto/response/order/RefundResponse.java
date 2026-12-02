package com.project.dacn.dto.response.order;

import com.project.dacn.common.constant.RefundRequestStatus;

import java.time.Instant;

public record RefundResponse(
        String refundRequestId,
        RefundRequestStatus status,
        String reason,
        Instant requestedAt,
        Instant decidedAt) {
}
