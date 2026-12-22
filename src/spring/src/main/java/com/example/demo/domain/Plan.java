package com.example.demo.domain;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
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
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/** One of the three plans (A volume / B balanced / C stable) computed by the algorithm server. */
@Entity
@Table(name = "plan")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Plan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "load_job_id", nullable = false)
    private LoadJob loadJob;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 1)
    private Strategy strategy;

    @Column(name = "placed_count", nullable = false)
    private int placedCount;

    @ElementCollection
    @CollectionTable(name = "plan_unplaced_box", joinColumns = @JoinColumn(name = "plan_id"))
    @Column(name = "box_id")
    private List<Long> unplacedBoxIds = new ArrayList<>();

    @Column(name = "fill_rate_pct", nullable = false, precision = 5, scale = 2)
    private BigDecimal fillRatePct;

    /** 0~100, algorithm server metrics.stability_score as is. */
    @Column(name = "stability_score", nullable = false)
    private int stabilityScore;

    @Column(name = "estimated_duration_sec")
    private Integer estimatedDurationSec;

    @Column(name = "stack_height_cm", nullable = false, precision = 5, scale = 1)
    private BigDecimal stackHeightCm;

    @Column(name = "layer_count")
    private Integer layerCount;

    @Embedded
    @AttributeOverride(name = "x", column = @Column(name = "cog_x", precision = 5, scale = 1))
    @AttributeOverride(name = "y", column = @Column(name = "cog_y", precision = 5, scale = 1))
    @AttributeOverride(name = "z", column = @Column(name = "cog_z", precision = 5, scale = 1))
    private Vec3Cm centerOfGravity;

    /** Pallets this plan needs; each becomes one execution. Grows when carried-over boxes need one more (DT-75). */
    @Column(name = "pallet_count", nullable = false)
    private int palletCount;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @OneToMany(mappedBy = "plan", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("seq ASC")
    private List<Placement> placements = new ArrayList<>();

    @Builder
    public Plan(LoadJob loadJob, Strategy strategy, int placedCount, List<Long> unplacedBoxIds,
                BigDecimal fillRatePct, int stabilityScore, Integer estimatedDurationSec,
                BigDecimal stackHeightCm, Integer layerCount, Vec3Cm centerOfGravity, int palletCount) {
        this.loadJob = loadJob;
        this.strategy = strategy;
        this.placedCount = placedCount;
        if (unplacedBoxIds != null) this.unplacedBoxIds.addAll(unplacedBoxIds);
        this.fillRatePct = fillRatePct;
        this.stabilityScore = stabilityScore;
        this.estimatedDurationSec = estimatedDurationSec;
        this.stackHeightCm = stackHeightCm;
        this.layerCount = layerCount;
        this.centerOfGravity = centerOfGravity;
        this.palletCount = palletCount;
        this.createdAt = OffsetDateTime.now();
    }

    public List<Placement> placementsOn(int palletSeq) {
        return placements.stream().filter(p -> p.getPalletSeq() == palletSeq).toList();
    }

    /** @return pallet number of the added pallet */
    public int addPallet() {
        return ++palletCount;
    }

    public void addPlacement(Placement placement) {
        placements.add(placement);
        placement.attachTo(this);
    }
}
