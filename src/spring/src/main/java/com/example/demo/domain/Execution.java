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
import jakarta.persistence.OneToOne;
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

/** Execution of a confirmed plan by the robot in Unreal. One per load job. */
@Entity
@Table(name = "execution")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Execution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "load_job_id", nullable = false, unique = true)
    private LoadJob loadJob;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "plan_id", nullable = false)
    private Plan plan;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ExecutionStatus status;

    @Column(name = "robot_id", length = 30)
    private String robotId;

    @Column(name = "pallet_id", length = 30)
    private String palletId;

    @Column(name = "started_at")
    private OffsetDateTime startedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    @OneToMany(mappedBy = "execution", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("seq ASC")
    private List<ExecutionStep> steps = new ArrayList<>();

    public Execution(LoadJob loadJob, Plan plan) {
        this.loadJob = loadJob;
        this.plan = plan;
        this.status = ExecutionStatus.READY;
    }

    /** Called once right after save, because the ID uses the generated execution id. */
    public void assignPallet(LocalDate day) {
        this.palletId = "PLT-%s-%04d".formatted(day.format(DateTimeFormatter.BASIC_ISO_DATE), id);
    }

    /** The pallet ID stays the one the server assigned; Unreal only echoes it back. */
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
