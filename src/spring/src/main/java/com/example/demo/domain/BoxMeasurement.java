package com.example.demo.domain;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/** One vision result for a box, kept so a re-measurement does not erase the earlier size (DT-50). */
@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class BoxMeasurement {

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MeasurementStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private RemeasureReason reason;

    @Embedded
    @AttributeOverride(name = "w", column = @Column(name = "measured_w", precision = 5, scale = 1))
    @AttributeOverride(name = "d", column = @Column(name = "measured_d", precision = 5, scale = 1))
    @AttributeOverride(name = "h", column = @Column(name = "measured_h", precision = 5, scale = 1))
    private SizeCm measured;

    @Column(name = "measured_at", nullable = false)
    private OffsetDateTime measuredAt;
}
