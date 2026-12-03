package com.project.dacn.repository.order;

import com.project.dacn.common.constant.OrderStatus;
import com.project.dacn.entity.order.Order;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {
    Optional<Order> findByOrderId(String orderId);

    /**
     * Lightweight rows for the dashboard. The service buckets the timestamps
     * in the store's timezone, so the query stays portable between PostgreSQL
     * and the H2 test profile.
     */
    @Query("""
            select o.status as status, o.total as total, o.createdAt as createdAt
            from Order o
            where o.createdAt >= :from and o.createdAt < :to
            """)
    List<DashboardOrderRow> findDashboardRows(@Param("from") Instant from,
                                              @Param("to") Instant to);

    interface DashboardOrderRow {
        OrderStatus getStatus();

        BigDecimal getTotal();

        Instant getCreatedAt();
    }

    Optional<Order> findByOrderIdAndCustomer_Id(String orderId, Long customerId);

    @EntityGraph(attributePaths = {"customer", "payment"})
    Optional<Order> findWithCustomerByOrderIdAndCustomer_Id(String orderId, Long customerId);

    boolean existsByOrderIdAndCustomer_Id(String orderId, Long customerId);

    @EntityGraph(attributePaths = {"customer", "payment"})
    @Query("""
            select o from Order o
            where o.customer.id = :customerId
              and (:status is null or o.status = :status)
              and (:q = '' or lower(o.orderId) like lower(concat('%', :#{escape(#q)}, '%'))
                   escape :#{escapeCharacter()})
              and (cast(:createdAfter as Instant) is null or o.createdAt >= :createdAfter)
            order by o.id desc
            """)
    Page<Order> searchForCustomer(@Param("customerId") Long customerId,
                                  @Param("q") String q,
                                  @Param("status") OrderStatus status,
                                  @Param("createdAfter") Instant createdAfter,
                                  Pageable pageable);

    @EntityGraph(attributePaths = {"customer", "payment"})
    @Query("""
            select o from Order o
            where (:status is null or o.status = :status)
              and (:q = ''
                or lower(o.orderId) like lower(concat('%', :q, '%'))
                or lower(o.recipientName) like lower(concat('%', :q, '%'))
                or lower(o.phone) like lower(concat('%', :q, '%'))
                or lower(o.customer.name) like lower(concat('%', :q, '%'))
                or lower(o.customer.phone) like lower(concat('%', :q, '%'))
                or lower(o.customer.user.email) like lower(concat('%', :q, '%')))
            order by o.id desc
            """)
    Page<Order> searchForStaff(@Param("q") String q,
                               @Param("status") OrderStatus status,
                               Pageable pageable);

    /** Keyset over non-terminal orders with a usable GHN code; caller caps the batch. */
    @Query("""
            select o from Order o
            where o.id > :afterId
              and o.ghnOrderCode is not null
              and o.ghnOrderCode <> ''
              and o.status in :statuses
            order by o.id asc
            """)
    List<Order> findGhnReconciliationCandidates(@Param("statuses") Collection<OrderStatus> statuses,
                                                 @Param("afterId") long afterId,
                                                 Pageable pageable);

    /**
     * Serializes staff decisions with payment settlement: both lock the same
     * order row, so an order cannot be cancelled and paid at the same time.
     */
    List<Order> findByStatusAndGhnCompletionDueAtLessThanEqualAndGhnOrderCodeIsNotNullOrderByIdAsc(
            OrderStatus status, Instant dueAt, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.orderId = :orderId")
    Optional<Order> findWithLockByOrderId(@Param("orderId") String orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.ghnOrderCode = :code")
    Optional<Order> findWithLockByGhnOrderCode(@Param("code") String code);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Order o set o.status = :next where o.orderId = :orderId and o.status = :current")
    int updateStatus(@Param("orderId") String orderId,
                     @Param("current") OrderStatus current,
                     @Param("next") OrderStatus next);
}
