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
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * One vision measurement of a physical box (POST /boxes/measurements).
 * REMEASURE results are stored too; only OK boxes enter the buffer.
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

    /** Null when the QR could not be read (status REMEASURE, reason QR_UNREADABLE). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tracking_no")
    private Shipment shipment;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_id", nullable = false)
    private Destination destination;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BoxStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private RemeasureReason reason;

    /** Declared size sent by vision (read from QR). */
    @Embedded
    @AttributeOverride(name = "w", column = @Column(name = "nominal_w", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "d", column = @Column(name = "nominal_d", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "h", column = @Column(name = "nominal_h", nullable = false, precision = 5, scale = 1))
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

    @Column(name = "measured_at", nullable = false)
    private OffsetDateTime measuredAt;

    public Box(Shipment shipment, Destination destination, MeasurementStatus measurementStatus,
               RemeasureReason reason, SizeCm nominal, SizeCm measured, OffsetDateTime measuredAt) {
        this.shipment = shipment;
        remeasure(destination, measurementStatus, reason, nominal, measured, measuredAt);
    }

    /** Overwrites a REMEASURE_WAITING record with a new measurement of the same box. */
    public void remeasure(Destination destination, MeasurementStatus measurementStatus, RemeasureReason reason,
                          SizeCm nominal, SizeCm measured, OffsetDateTime measuredAt) {
        this.destination = destination;
        this.status = measurementStatus == MeasurementStatus.OK ? BoxStatus.BUFFERED : BoxStatus.REMEASURE_WAITING;
        this.reason = measurementStatus == MeasurementStatus.OK ? null : reason;
        this.nominal = nominal;
        this.measured = measured;
        this.measuredAt = measuredAt;
    }

    public String getTrackingNo() {
        return shipment == null ? null : shipment.getTrackingNo();
    }

    public void assignTo(LoadJob loadJob) {
        this.loadJob = loadJob;
        this.status = BoxStatus.ASSIGNED;
    }

    /** Back to the buffer when a load job is cancelled before execution. */
    public void releaseToBuffer() {
        this.loadJob = null;
        this.status = BoxStatus.BUFFERED;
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
