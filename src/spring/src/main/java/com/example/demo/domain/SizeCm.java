package com.example.demo.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Box size in cm (w >= d), stored as DECIMAL(5,1).
 * Column names are overridden per usage (nominal_*, measured_*).
 */
@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class SizeCm {

    @Column(precision = 5, scale = 1)
    private BigDecimal w;

    @Column(precision = 5, scale = 1)
    private BigDecimal d;

    @Column(precision = 5, scale = 1)
    private BigDecimal h;
}
