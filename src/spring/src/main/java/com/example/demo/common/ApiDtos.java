package com.example.demo.common;

import com.example.demo.domain.SizeCm;
import com.example.demo.domain.Vec3Cm;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Small value objects shared by API responses. */
public final class ApiDtos {

    private ApiDtos() {
    }

    /** {"w", "d", "h"} in cm. */
    public record SizeCmDto(@NotNull BigDecimal w, @NotNull BigDecimal d, @NotNull BigDecimal h) {
        public static SizeCmDto of(SizeCm size) {
            return size == null ? null : new SizeCmDto(size.getW(), size.getD(), size.getH());
        }

        public boolean isPositive() {
            return w.signum() > 0 && d.signum() > 0 && h.signum() > 0;
        }

        /** Rounded to DECIMAL(5,1). */
        public SizeCm toEntity() {
            return new SizeCm(w.setScale(1, RoundingMode.HALF_UP), d.setScale(1, RoundingMode.HALF_UP),
                    h.setScale(1, RoundingMode.HALF_UP));
        }
    }

    /** {"x", "y", "z"} in cm. */
    public record Vec3CmDto(BigDecimal x, BigDecimal y, BigDecimal z) {
        public static Vec3CmDto of(Vec3Cm v) {
            return v == null ? null : new Vec3CmDto(v.getX(), v.getY(), v.getZ());
        }
    }
}
