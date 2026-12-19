package com.example.demo.box;

import com.example.demo.common.ApiDtos.SizeCmDto;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Handling;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.RemeasureReason;
import com.example.demo.shipment.ShipmentDtos;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class BoxDtos {

    private BoxDtos() {
    }

    /** destinationCode and nominalCm are required unless status is REJECT (QR unreadable). */
    public record MeasurementCreate(
            @Pattern(regexp = ShipmentDtos.TRACKING_NO_PATTERN) String trackingNo,
            String destinationCode,
            @Valid SizeCmDto nominalCm,
            @Valid SizeCmDto measuredCm,
            @NotNull MeasurementStatus status,
            RemeasureReason reason,
            @NotNull OffsetDateTime measuredAt) {
    }

    public record Buffer(long count, int capacity) {
    }

    /** @param rejectBoxId the QR-unreadable reject this planned box is taken to be */
    public record ExcludeRequest(@NotNull Long rejectBoxId) {
    }

    public record MeasurementResult(
            Long boxId,
            String trackingNo,
            BoxStatus status,
            Long destinationId,
            Buffer buffer,
            Long loadJobId) {
    }

    public record BoxView(
            Long boxId,
            String trackingNo,
            Long destinationId,
            String destinationCode,
            BoxStatus status,
            RemeasureReason reason,
            SizeCmDto nominalCm,
            SizeCmDto measuredCm,
            BigDecimal weightKg,
            List<Handling> handling,
            String contents,
            String meshCode,
            Long loadJobId,
            OffsetDateTime measuredAt,
            List<MeasurementView> measurements,
            Long matchedBoxId) {

        public static BoxView of(Box box) {
            var shipment = box.getShipment();
            var destination = box.getDestination();
            return new BoxView(box.getId(), box.getTrackingNo(),
                    destination == null ? null : destination.getId(),
                    destination == null ? null : destination.getCode(), box.getStatus(), box.getReason(),
                    SizeCmDto.of(box.getNominal()), SizeCmDto.of(box.getMeasured()),
                    shipment == null ? null : shipment.getWeightKg(),
                    shipment == null ? List.of() : shipment.getHandling().stream().sorted().toList(),
                    shipment == null ? null : shipment.getContents(),
                    box.getMeshCode(),
                    box.getLoadJob() == null ? null : box.getLoadJob().getId(),
                    box.getMeasuredAt(),
                    box.getMeasurements().stream().map(m -> new MeasurementView(m.getStatus(), m.getReason(),
                            SizeCmDto.of(m.getMeasured()), m.getMeasuredAt())).toList(),
                    box.getMatchedBox() == null ? null : box.getMatchedBox().getId());
        }
    }

    /** One entry of the measurement history, oldest first (1차, 2차, ...). */
    public record MeasurementView(MeasurementStatus status, RemeasureReason reason, SizeCmDto measuredCm,
                                  OffsetDateTime measuredAt) {
    }
}
