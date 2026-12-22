package com.example.demo.domain;

import java.math.BigDecimal;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Placement of one box in a plan. Same shape as the Unreal WebSocket message. */
@Entity
@Table(name = "placement", uniqueConstraints = @UniqueConstraint(columnNames = {"plan_id", "seq"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Placement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "plan_id", nullable = false)
    private Plan plan;

    /** Order in which the robot places boxes, from 1. */
    /** Unique within the plan, across pallets. */
    @Column(nullable = false)
    private int seq;

    /** 1-based pallet of the plan this box goes on. */
    @Column(name = "pallet_seq", nullable = false)
    private int palletSeq;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "box_id", nullable = false)
    private Box box;

    /** Size along x/y/z after rotation. */
    @Embedded
    @AttributeOverride(name = "x", column = @Column(name = "size_x", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "y", column = @Column(name = "size_y", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "z", column = @Column(name = "size_z", nullable = false, precision = 5, scale = 1))
    private Vec3Cm size;

    /** Bottom-center of the box, relative to the pallet origin. */
    @Embedded
    @AttributeOverride(name = "x", column = @Column(name = "pos_x", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "y", column = @Column(name = "pos_y", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "z", column = @Column(name = "pos_z", nullable = false, precision = 5, scale = 1))
    private Vec3Cm position;

    /**
     * Size and spot as the plan made them, before re-plans (DT-34) and measured sizes (DT-64) moved the box;
     * the as-is comparison (DT-41) needs them. Null on rows saved before 12-22: then size/position were never changed.
     */
    @Embedded
    @AttributeOverride(name = "x", column = @Column(name = "planned_size_x", precision = 5, scale = 1))
    @AttributeOverride(name = "y", column = @Column(name = "planned_size_y", precision = 5, scale = 1))
    @AttributeOverride(name = "z", column = @Column(name = "planned_size_z", precision = 5, scale = 1))
    private Vec3Cm plannedSize;

    @Embedded
    @AttributeOverride(name = "x", column = @Column(name = "planned_pos_x", precision = 5, scale = 1))
    @AttributeOverride(name = "y", column = @Column(name = "planned_pos_y", precision = 5, scale = 1))
    @AttributeOverride(name = "z", column = @Column(name = "planned_pos_z", precision = 5, scale = 1))
    private Vec3Cm plannedPosition;

    /** Pallet the plan put the box on, before it was carried over (DT-75). Null on rows saved before 12-22 until carried over. */
    @Column(name = "planned_pallet_seq")
    private Integer plannedPalletSeq;

    /** 0 or 90. */
    @Column(name = "yaw_deg", nullable = false)
    private int yawDeg;

    private Integer layer;

    public Placement(int seq, int palletSeq, Box box, Vec3Cm size, Vec3Cm position, int yawDeg, Integer layer) {
        if (yawDeg != 0 && yawDeg != 90) {
            throw new IllegalArgumentException("yawDeg must be 0 or 90: " + yawDeg);
        }
        this.seq = seq;
        this.palletSeq = palletSeq;
        this.plannedPalletSeq = palletSeq;
        this.box = box;
        this.size = size;
        this.position = position;
        this.plannedSize = size;
        this.plannedPosition = position;
        this.yawDeg = yawDeg;
        this.layer = layer;
    }

    public Vec3Cm plannedSize() {
        return plannedSize == null ? size : plannedSize;
    }

    public Vec3Cm plannedPosition() {
        return plannedPosition == null ? position : plannedPosition;
    }

    public int plannedPalletSeq() {
        return plannedPalletSeq == null ? palletSeq : plannedPalletSeq;
    }

    /** No room left on its pallet while loading: the box goes on a later one (DT-75). It keeps its seq. */
    public void carryTo(int palletSeq) {
        this.plannedPalletSeq = plannedPalletSeq(); // older rows have none yet
        this.palletSeq = palletSeq;
    }

    /** The box was measured a little off its planned size, or a box under it was (DT-64): same spot, same layer. */
    public void resize(Vec3Cm size, BigDecimal z) {
        this.size = size;
        this.position = new Vec3Cm(position.getX(), position.getY(), z);
    }

    /** Re-planned spot after a box under it dropped out (DT-34). Layer is unknown until counted again. */
    public void moveTo(Vec3Cm size, Vec3Cm position, int yawDeg) {
        this.size = size;
        this.position = position;
        this.yawDeg = yawDeg;
        this.layer = null;
    }

    void attachTo(Plan plan) {
        this.plan = plan;
    }
}
