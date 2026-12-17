package com.example.demo.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "destination")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Destination {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** A~D for now (Incheon based). Managed as a table so more can be added. */
    @Column(nullable = false, unique = true, length = 10)
    private String code;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(name = "buffer_capacity", nullable = false)
    private int bufferCapacity;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pallet_type_id", nullable = false)
    private PalletType palletType;

    @Column(nullable = false)
    private boolean active;

    public Destination(String code, String name, int bufferCapacity, PalletType palletType) {
        this.code = code;
        this.name = name;
        this.bufferCapacity = bufferCapacity;
        this.palletType = palletType;
        this.active = true;
    }

    public void update(String name, Integer bufferCapacity, PalletType palletType, Boolean active) {
        if (name != null) this.name = name;
        if (bufferCapacity != null) this.bufferCapacity = bufferCapacity;
        if (palletType != null) this.palletType = palletType;
        if (active != null) this.active = active;
    }
}
