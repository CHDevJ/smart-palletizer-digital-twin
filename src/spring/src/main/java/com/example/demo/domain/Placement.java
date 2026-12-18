package com.example.demo.domain;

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
        this.box = box;
        this.size = size;
        this.position = position;
        this.yawDeg = yawDeg;
        this.layer = layer;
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
