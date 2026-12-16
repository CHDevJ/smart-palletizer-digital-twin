package com.example.demo.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * x/y/z in cm, stored as DECIMAL(5,1).
 * Origin is the pallet's left-front-bottom corner (x width, y depth, z height).
 */
@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class Vec3Cm {

    @Column(precision = 5, scale = 1)
    private BigDecimal x;

    @Column(precision = 5, scale = 1)
    private BigDecimal y;

    @Column(precision = 5, scale = 1)
    private BigDecimal z;
}
