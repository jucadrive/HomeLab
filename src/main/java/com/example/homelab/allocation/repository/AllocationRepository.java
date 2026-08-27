package com.example.homelab.allocation.repository;

import com.example.homelab.allocation.domain.InventoryAllocation;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AllocationRepository extends JpaRepository<InventoryAllocation, Long> {
}
