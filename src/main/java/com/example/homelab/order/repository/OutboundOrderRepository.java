package com.example.homelab.order.repository;

import com.example.homelab.order.domain.OutboundOrder;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface OutboundOrderRepository extends JpaRepository<OutboundOrder, Long> {

    @Query(
            """
                    select o
                    from OutboundOrder o
                    join fetch o.product
                    join fetch o.warehouse
                    where o.requestId = :requestId
                    """
    )
    Optional<OutboundOrder> findByRequestId(String requestId);
}
