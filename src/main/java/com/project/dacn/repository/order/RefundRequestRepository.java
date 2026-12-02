package com.project.dacn.repository.order;

import com.project.dacn.entity.order.RefundRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RefundRequestRepository extends JpaRepository<RefundRequest, Long> {

    Optional<RefundRequest> findByOrder_OrderId(String orderId);

    @EntityGraph(attributePaths = "order")
    List<RefundRequest> findByOrder_OrderIdIn(Collection<String> orderIds);

    /** Serializes refund lifecycle transitions on the refund row. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RefundRequest r where r.order.orderId = :orderId")
    Optional<RefundRequest> findWithLockByOrder_OrderId(@Param("orderId") String orderId);

    boolean existsByOrder_Id(Long orderId);
}
