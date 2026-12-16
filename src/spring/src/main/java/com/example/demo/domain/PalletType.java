package com.example.demo.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Entity
@Table(name = "pallet_type")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PalletType {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(name = "length_cm", nullable = false, precision = 5, scale = 1)
    private BigDecimal lengthCm;

    @Column(name = "width_cm", nullable = false, precision = 5, scale = 1)
    private BigDecimal widthCm;

    /** Pallet deck thickness. 15cm assumed (T11), not final. */
    @Column(name = "deck_height_cm", precision = 5, scale = 1)
    private BigDecimal deckHeightCm;

    /** Stack height limit = 150cm total - deck height. Sent to algorithm server as max_height. */
    @Column(name = "max_stack_height_cm", precision = 5, scale = 1)
    private BigDecimal maxStackHeightCm;

    public PalletType(String name, BigDecimal lengthCm, BigDecimal widthCm,
                      BigDecimal deckHeightCm, BigDecimal maxStackHeightCm) {
        this.name = name;
        this.lengthCm = lengthCm;
        this.widthCm = widthCm;
        this.deckHeightCm = deckHeightCm;
        this.maxStackHeightCm = maxStackHeightCm;
    }
}
