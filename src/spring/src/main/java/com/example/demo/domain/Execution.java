package com.example.demo.domain;

import jakarta.persistence.CascadeType;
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
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** One pallet of a confirmed plan, loaded by the robot in Unreal. A plan with N pallets has N executions. */
@Entity
@Table(name = "execution")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Execution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "load_job_id", nullable = false)
    private LoadJob loadJob;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "plan_id", nullable = false)
    private Plan plan;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ExecutionStatus status;

    @Column(name = "robot_id", length = 30)
    private String robotId;

    /** 1-based pallet of the plan. */
    @Column(name = "pallet_seq", nullable = false)
    private int palletSeq;

    /** Made by the server: PLT-yyyyMMdd-{destination}-{pallet number of that line's day, 2 digits}. Unreal only echoes it back. */
    @Column(name = "pallet_id", length = 30)
    private String palletId;

    /** Placement seq sent with step.assign and not reported yet; null when the robot is free. */
    @Column(name = "dispatched_seq")
    private Integer dispatchedSeq;

    @Column(name = "started_at")
    private OffsetDateTime startedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    @OneToMany(mappedBy = "execution", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("seq ASC")
    private List<ExecutionStep> steps = new ArrayList<>();

    /** @param lastToday highest pallet number this destination already got today, so a second load job does not reuse -01 */
    public Execution(LoadJob loadJob, Plan plan, int palletSeq, LocalDate day, int lastToday) {
        this.loadJob = loadJob;
        this.plan = plan;
        this.palletSeq = palletSeq;
        this.palletId = "%s%02d".formatted(palletIdPrefix(day, loadJob.getDestination().getCode()),
                lastToday + palletSeq);
        this.status = ExecutionStatus.READY;
    }

    public static String palletIdPrefix(LocalDate day, String destinationCode) {
        return "PLT-%s-%s-".formatted(day.format(DateTimeFormatter.BASIC_ISO_DATE), destinationCode);
    }

    public List<Placement> placements() {
        return plan.placementsOn(palletSeq);
    }

    public void dispatched(Integer seq) {
        this.dispatchedSeq = seq;
    }

    public void start(String robotId) {
        this.robotId = robotId;
        this.status = ExecutionStatus.RUNNING;
        this.startedAt = OffsetDateTime.now();
    }

    public void finish(ExecutionStatus status) {
        this.status = status;
        this.completedAt = OffsetDateTime.now();
    }

    public void addStep(ExecutionStep step) {
        steps.add(step);
        step.attachTo(this);
    }
}
