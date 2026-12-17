package com.example.demo.destination;

import com.example.demo.domain.Destination;
import com.example.demo.domain.PalletType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

public final class DestinationDtos {

    private DestinationDtos() {
    }

    public record DestinationCreate(
            @NotBlank @Size(max = 10) String code,
            @NotBlank @Size(max = 50) String name,
            @Min(1) Integer bufferCapacity,
            @NotNull Long palletTypeId) {
    }

    /** PATCH: only the fields present are changed. */
    public record DestinationUpdate(
            @Size(min = 1, max = 50) String name,
            @Min(1) Integer bufferCapacity,
            Long palletTypeId,
            Boolean active) {
    }

    public record DestinationView(
            Long destinationId,
            String code,
            String name,
            int bufferCapacity,
            Long palletTypeId,
            boolean active) {

        static DestinationView of(Destination d) {
            return new DestinationView(d.getId(), d.getCode(), d.getName(), d.getBufferCapacity(),
                    d.getPalletType().getId(), d.isActive());
        }
    }

    public record PalletTypeView(
            Long palletTypeId,
            String name,
            BigDecimal lengthCm,
            BigDecimal widthCm,
            BigDecimal deckHeightCm,
            BigDecimal maxStackHeightCm) {

        static PalletTypeView of(PalletType p) {
            return new PalletTypeView(p.getId(), p.getName(), p.getLengthCm(), p.getWidthCm(),
                    p.getDeckHeightCm(), p.getMaxStackHeightCm());
        }
    }

    public record DestinationList(List<DestinationView> items, long total) {
    }

    public record PalletTypeList(List<PalletTypeView> items) {
    }
}
