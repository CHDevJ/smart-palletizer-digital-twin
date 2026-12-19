package com.example.demo.shipment;

import com.example.demo.common.ApiDtos.SizeCmDto;
import com.example.demo.domain.Handling;
import com.example.demo.domain.Shipment;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

public final class ShipmentDtos {

    public static final String TRACKING_NO_PATTERN = "^[0-9]{12}$";

    private ShipmentDtos() {
    }

    public record ShipmentCreate(
            @NotNull @Pattern(regexp = TRACKING_NO_PATTERN) String trackingNo,
            @NotBlank String destinationCode,
            @NotNull @Valid SizeCmDto nominalCm,
            @Positive BigDecimal weightKg,
            Set<Handling> handling,
            @Size(max = 200) String contents) {
    }

    public record CreateShipmentsRequest(@NotEmpty List<@NotNull @Valid ShipmentCreate> items) {
    }

    /** @param boxes pass their boxIds to POST /load-jobs so a simulation plans only this upload (DT-50) */
    public record CreateShipmentsResponse(int created, List<CreatedBox> boxes) {
    }

    public record CreatedBox(Long boxId, String trackingNo, Long destinationId, String destinationCode) {
    }

    public record ShipmentView(
            String trackingNo,
            String destinationCode,
            SizeCmDto nominalCm,
            BigDecimal weightKg,
            List<Handling> handling,
            String contents,
            OffsetDateTime registeredAt) {

        static ShipmentView of(Shipment s) {
            return new ShipmentView(s.getTrackingNo(), s.getDestination().getCode(), SizeCmDto.of(s.getNominal()),
                    s.getWeightKg(), s.getHandling().stream().sorted().toList(), s.getContents(),
                    s.getRegisteredAt());
        }
    }
}
