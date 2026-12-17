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

    /**
     * Incremented on every plan request. A planning run only saves its result
     * if this number is unchanged, so a stale run cannot overwrite a newer one.
     */
    @Column(name = "confirmed_at")
    private OffsetDateTime confirmedAt;

    @Column(name = "plan_request_no", nullable = false)
    private int planRequestNo;

    @Column(name = "plan_error_code", length = 30)
    private String planErrorCode;

    public LoadJob(Destination destination, PalletType palletType, LoadJobCreatedBy createdBy) {
        this.destination = destination;
        this.palletType = palletType;
        this.createdBy = createdBy;
        this.status = LoadJobStatus.PLANNING;
        this.createdAt = OffsetDateTime.now();
    }

    public LoadJob(Destination destination, LoadJobCreatedBy createdBy) {
        this(destination, destination.getPalletType(), createdBy);
    }

    public boolean isConfirmedOrLater() {
        return switch (status) {
            case CONFIRMED, EXECUTING, COMPLETED, FAILED, CANCELLED -> true;
            case PLANNING, PLANNED, PLAN_FAILED -> false;
        };
    }

    /** Starts a new planning round and returns its number. */
    public int startPlanning() {
        this.status = LoadJobStatus.PLANNING;
        this.planErrorCode = null;
        return ++this.planRequestNo;
    }

    public void planSucceeded() {
        this.status = LoadJobStatus.PLANNED;
        this.planErrorCode = null;
    }

    public void planFailed(String errorCode) {
        this.status = LoadJobStatus.PLAN_FAILED;
        this.planErrorCode = errorCode;
    }

    public void changeStatus(LoadJobStatus status) {
        this.status = status;
    }

    public void confirm(Plan plan) {
        this.confirmedPlan = plan;
        this.status = LoadJobStatus.CONFIRMED;
        this.confirmedAt = OffsetDateTime.now();
    }
}
