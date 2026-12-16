package com.example.demo.domain;

import jakarta.persistence.Column;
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
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/** One load job = one pallet. Created when a destination buffer is full (AUTO) or from the web (MANUAL). */
@Entity
@Table(name = "load_job")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoadJob {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_id", nullable = false)
    private Destination destination;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pallet_type_id", nullable = false)
    private PalletType palletType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LoadJobStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "created_by", nullable = false, length = 10)
    private LoadJobCreatedBy createdBy;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @OneToMany(mappedBy = "loadJob")
    private List<Box> boxes = new ArrayList<>();

    /** Plan chosen by the user. Null until confirmed. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "confirmed_plan_id")
    private Plan confirmedPlan;

    public LoadJob(Destination destination, LoadJobCreatedBy createdBy) {
        this.destination = destination;
        this.palletType = destination.getPalletType();
        this.createdBy = createdBy;
        this.status = LoadJobStatus.PLANNING;
        this.createdAt = OffsetDateTime.now();
    }

    public void changeStatus(LoadJobStatus status) {
        this.status = status;
    }

    public void confirm(Plan plan) {
        this.confirmedPlan = plan;
        this.status = LoadJobStatus.CONFIRMED;
    }
}
