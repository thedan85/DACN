package com.project.dacn.entity.order;

import com.project.dacn.common.constant.RefundRequestStatus;
import com.project.dacn.common.util.BusinessId;
import com.project.dacn.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.NaturalId;

import java.time.Instant;

@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@Entity
@Table(name = "refund_requests")
public class RefundRequest extends BaseEntity {

    @NaturalId
    @Column(name = "refund_request_id", nullable = false, unique = true)
    private String refundRequestId;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", referencedColumnName = "id", unique = true,
            foreignKey = @ForeignKey(name = "fk_refund_requests_order"))
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(name = "refund_status", nullable = false, length = 20)
    @lombok.Builder.Default
    private RefundRequestStatus status = RefundRequestStatus.PENDING;

    @Column(name = "refund_reason", nullable = false)
    private String reason;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Override
    protected String getBusinessId() {
        return refundRequestId;
    }

    @Override
    protected void setBusinessId(String businessId) {
        this.refundRequestId = businessId;
    }

    @Override
    protected String getBusinessIdPrefix() {
        return "RFD";
    }

    @Override
    protected String buildBusinessId() {
        return order != null && order.getOrderId() != null
                ? BusinessId.child("RFD", order.getOrderId())
                : BusinessId.random("RFD");
    }
}
