package com.example.demo.common;

import com.example.demo.domain.SizeCm;
import com.example.demo.domain.Vec3Cm;

import java.math.BigDecimal;

/** Small value objects shared by API responses. */
public final class ApiDtos {

    private ApiDtos() {
    }

    /** {"w", "d", "h"} in cm. */
    public record SizeCmDto(BigDecimal w, BigDecimal d, BigDecimal h) {
        public static SizeCmDto of(SizeCm size) {
            return size == null ? null : new SizeCmDto(size.getW(), size.getD(), size.getH());
        }
    }

    /** {"x", "y", "z"} in cm. */
    public record Vec3CmDto(BigDecimal x, BigDecimal y, BigDecimal z) {
        public static Vec3CmDto of(Vec3Cm v) {
            return v == null ? null : new Vec3CmDto(v.getX(), v.getY(), v.getZ());
        }
    }
}
