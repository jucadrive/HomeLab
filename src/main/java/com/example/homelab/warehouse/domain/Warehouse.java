package com.example.homelab.warehouse.domain;

import jakarta.persistence.*;
import lombok.Getter;

@Entity
@Table(name = "warehouse")
@Getter
public class Warehouse {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 30)
    private String code;

    @Column(nullable = false, length = 100)
    private String name;

    protected Warehouse() {

    }

    public Warehouse(String code, String name) {
        this.code = code;
        this.name = name;
    }
}
