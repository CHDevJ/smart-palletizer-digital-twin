package com.example.demo.plan;

import com.example.demo.common.ApiDtos.Vec3CmDto;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.Strategy;

import java.math.BigDecimal;
import java.util.List;

public final class PlanDtos {

    private PlanDtos() {
    }

    public record PlanRequestAccepted(Long loadJobId, LoadJobStatus status) {
    }

    /**
     * Plans of a load job. {@code status} and {@code planErrorCode} are extra to openapi.yaml
     * so the web can poll until SSE is in place.
     */
    public record PlanList(Long loadJobId, LoadJobStatus status, String planErrorCode, List<PlanSummary> items) {
    }

    public record PlanSummary(
            Long planId,
            Strategy strategy,
            int placedCount,
            List<Long> unplacedBoxIds,
            BigDecimal fillRatePct,
            int stabilityScore,
            Integer estimatedDurationSec,
            BigDecimal stackHeightCm,
            Integer layerCount,
            Vec3CmDto centerOfGravityCm,
            int palletCount) {

        public static PlanSummary of(Plan plan) {
            return new PlanSummary(plan.getId(), plan.getStrategy(), plan.getPlacedCount(),
                    List.copyOf(plan.getUnplacedBoxIds()), plan.getFillRatePct(), plan.getStabilityScore(),
                    plan.getEstimatedDurationSec(), plan.getStackHeightCm(), plan.getLayerCount(),
                    Vec3CmDto.of(plan.getCenterOfGravity()), plan.getPalletCount());
        }
    }

    /** Same shape as the Unreal WebSocket placements. */
    public record PlacementDto(
            int seq,
            int palletSeq,
            Long boxId,
            String meshCode,
            Vec3CmDto sizeCm,
            Vec3CmDto positionCm,
            int yawDeg,
            Integer layer) {

        public static PlacementDto of(Placement p) {
            return new PlacementDto(p.getSeq(), p.getPalletSeq(), p.getBox().getId(), p.getBox().getMeshCode(),
                    Vec3CmDto.of(p.getSize()), Vec3CmDto.of(p.getPosition()), p.getYawDeg(), p.getLayer());
        }
    }

    public record PlanDetail(
            Long planId,
            Long loadJobId,
            Strategy strategy,
            Long palletTypeId,
            List<PlacementDto> placements) {

        static PlanDetail of(Plan plan) {
            return new PlanDetail(plan.getId(), plan.getLoadJob().getId(), plan.getStrategy(),
                    plan.getLoadJob().getPalletType().getId(),
                    plan.getPlacements().stream().map(PlacementDto::of).toList());
        }
    }
}
