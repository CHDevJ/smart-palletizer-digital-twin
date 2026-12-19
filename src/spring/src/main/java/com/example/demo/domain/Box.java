package com.example.demo.domain;

import jakarta.persistence.AttributeOverride;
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
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * One vision measurement of a physical box (POST /boxes/measurements).
 * REMEASURE and REJECT results are stored too; only OK boxes enter the buffer.
 * Vision decides REJECT (Vision/docs/judgement-rules.md). A REJECT without QR (QR_UNREADABLE)
 * has no shipment, destination or nominal size.
 * Weight, handling and contents come from the linked {@link Shipment}.
 */
@Entity
@Table(name = "box", indexes = {
        @Index(name = "idx_box_destination_status", columnList = "destination_id, status"),
        @Index(name = "idx_box_tracking_no", columnList = "tracking_no")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Box {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Null when the QR could not be read (status REJECTED, reason QR_UNREADABLE). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tracking_no")
    private Shipment shipment;

    /** Null for REJECTED boxes. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "destination_id")
    private Destination destination;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BoxStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private RemeasureReason reason;

    /** Declared size sent by vision (read from QR). Null for REJECTED boxes. */
    @Embedded
    @AttributeOverride(name = "w", column = @Column(name = "nominal_w", precision = 5, scale = 1))
    @AttributeOverride(name = "d", column = @Column(name = "nominal_d", precision = 5, scale = 1))
    @AttributeOverride(name = "h", column = @Column(name = "nominal_h", precision = 5, scale = 1))
    private SizeCm nominal;

    /** Measured size, required when OK. Used for loading. */
    @Embedded
    @AttributeOverride(name = "w", column = @Column(name = "measured_w", precision = 5, scale = 1))
    @AttributeOverride(name = "d", column = @Column(name = "measured_d", precision = 5, scale = 1))
    @AttributeOverride(name = "h", column = @Column(name = "measured_h", precision = 5, scale = 1))
    private SizeCm measured;

    /** Unreal box mesh code, e.g. BOX_M_04. */
    @Column(name = "mesh_code", length = 30)
    private String meshCode;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "load_job_id")
    private LoadJob loadJob;

    /** How many REMEASURE results this box got, for the 재측정률 metric (DT-40). */
    @Column(name = "remeasure_count", nullable = false)
    private int remeasureCount;

    /** Null while EXPECTED. */
    @Column(name = "measured_at")
    private OffsetDateTime measuredAt;

    /**
     * Only on a QR-unreadable reject: the planned box the operator excluded for it (DT-50).
     * The two are one physical box, so metrics count only the planned one.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "matched_box_id")
    private Box matchedBox;

    /** Every vision result in order (1차, 2차, ...); the fields above hold the latest one. */
    @ElementCollection
    @CollectionTable(name = "box_measurement", joinColumns = @JoinColumn(name = "box_id"))
    @OrderColumn(name = "seq")
    @BatchSize(size = 100) // box lists page up to 100
    private List<BoxMeasurement> measurements = new ArrayList<>();

    /** Registered from QR info before it arrives, so a simulation can plan it. */
    public static Box expected(Shipment shipment) {
        Box box = new Box();
        box.shipment = shipment;
        box.destination = shipment.getDestination();
        box.status = BoxStatus.EXPECTED;
        box.nominal = shipment.getNominal();
        return box;
    }

    public Box(Shipment shipment, Destination destination, MeasurementStatus measurementStatus,
               RemeasureReason reason, SizeCm nominal, SizeCm measured, OffsetDateTime measuredAt) {
        this.shipment = shipment;
        remeasure(destination, measurementStatus, reason, nominal, measured, measuredAt);
    }

    /** Fills an EXPECTED record, or overwrites a REMEASURE_WAITING one, with a measurement of the same box. */
    public void remeasure(Destination destination, MeasurementStatus measurementStatus, RemeasureReason reason,
                          SizeCm nominal, SizeCm measured, OffsetDateTime measuredAt) {
        this.destination = destination;
        if (measurementStatus == MeasurementStatus.REMEASURE) {
            remeasureCount++;
        }
        this.status = switch (measurementStatus) {
            case OK -> BoxStatus.BUFFERED;
            case REMEASURE -> BoxStatus.REMEASURE_WAITING;
            case REJECT -> BoxStatus.REJECTED;
        };
        this.reason = switch (measurementStatus) {
            case OK -> null;
            case REMEASURE -> reason;
            case REJECT -> reason == null ? RemeasureReason.QR_UNREADABLE : reason;
        };
        this.nominal = nominal;
        this.measured = measured;
        this.measuredAt = measuredAt;
        measurements.add(new BoxMeasurement(measurementStatus, this.reason, measured, measuredAt));
    }

    public String getTrackingNo() {
        return shipment == null ? null : shipment.getTrackingNo();
    }

    public void assignTo(LoadJob loadJob) {
        this.loadJob = loadJob;
    }

    /** Free for the next simulation when a load job is cancelled before execution. */
    public void release() {
        this.loadJob = null;
    }

    /** The operator decided this planned box is the one whose QR could not be read: it will not come (DT-34). */
    public void excludeAsUnreadable() {
        this.status = BoxStatus.REJECTED;
        this.reason = RemeasureReason.QR_UNREADABLE;
    }

    /** A QR-unreadable reject that has no tracking number, destination or matched box yet. */
    public boolean isUnmatchedUnreadableReject() {
        return status == BoxStatus.REJECTED && reason == RemeasureReason.QR_UNREADABLE && shipment == null
                && matchedBox == null;
    }

    public void matchTo(Box planned) {
        this.matchedBox = planned;
    }

    public void markPlaced() {
        this.status = BoxStatus.PLACED;
    }

    public void markFailed() {
        this.status = BoxStatus.FAILED;
    }

    public void setMeshCode(String meshCode) {
        this.meshCode = meshCode;
    }
}
