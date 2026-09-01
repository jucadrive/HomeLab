package com.example.homelab.inventory.repository;

import com.example.homelab.inventory.domain.Inventory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    @Query("""
            select i.id
            from Inventory i
            where i.product.id = :productId
            and i.warehouse.id = :warehouseId
            """)
    Optional<Long> findByProductIdAndWarehouseId(
            @Param("productId") Long productId,
            @Param("warehouseId") Long warehouseId
    );

    @Modifying
    @Query(
            """
                    update Inventory i
                    set i.reservedQuantity = i.reservedQuantity + :quantity
                    where i.product.id = :productId
                    and i.warehouse.id = :warehouseId
                    and i.reservedQuantity + :quantity <= i.onHandQuantity
                    """
    )
    int reserveAtomically(
            @Param("productId") Long productId,
            @Param("warehouseId") Long warehouseId,
            @Param("quantity") int quantity
    );
}
