package com.example.demo.domain;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Result of placing one box during an execution, reported by Unreal. */
@Entity
@Table(name = "execution_step", uniqueConstraints = @UniqueConstraint(columnNames = {"execution_id", "seq"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExecutionStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "execution_id", nullable = false)
    private Execution execution;

    @Column(nullable = false)
    private int seq;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "box_id", nullable = false)
    private Box box;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private StepResult result;

    @Embedded
    @AttributeOverride(name = "x", column = @Column(name = "actual_x", precision = 5, scale = 1))
    @AttributeOverride(name = "y", column = @Column(name = "actual_y", precision = 5, scale = 1))
    @AttributeOverride(name = "z", column = @Column(name = "actual_z", precision = 5, scale = 1))
    private Vec3Cm actualPosition;

    @Column(name = "actual_yaw_deg")
    private Integer actualYawDeg;

    /** Distance between planned and actual position. */
    @Column(name = "position_error_cm", precision = 5, scale = 1)
    private BigDecimal positionErrorCm;

    /** GRIP_FAILED, COLLISION, OUT_OF_REACH, ... */
    @Column(name = "error_code", length = 30)
    private String errorCode;

    @Column(name = "picked_at")
    private OffsetDateTime pickedAt;

    @Column(name = "placed_at")
    private OffsetDateTime placedAt;

    @Builder
    public ExecutionStep(int seq, Box box, StepResult result, Vec3Cm actualPosition, Integer actualYawDeg,
                         BigDecimal positionErrorCm, String errorCode,
                         OffsetDateTime pickedAt, OffsetDateTime placedAt) {
        this.seq = seq;
        this.box = box;
        this.result = result;
        this.actualPosition = actualPosition;
        this.actualYawDeg = actualYawDeg;
        this.positionErrorCm = positionErrorCm;
        this.errorCode = errorCode;
        this.pickedAt = pickedAt;
        this.placedAt = placedAt;
    }

    void attachTo(Execution execution) {
        this.execution = execution;
    }
}
