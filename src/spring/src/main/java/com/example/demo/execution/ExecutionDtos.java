package com.example.demo.execution;

import com.example.demo.common.ApiDtos.Vec3CmDto;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.StepResult;
import com.example.demo.plan.PlanDtos.PlacementDto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class ExecutionDtos {

    private ExecutionDtos() {
    }

    /** failed includes SKIPPED, so done + failed reaches total when the run ends. */
    public record Progress(long done, long failed, int total) {

        public static Progress of(Execution e) {
            long done = e.getSteps().stream().filter(s -> s.getResult() == StepResult.PLACED).count();
            return new Progress(done, e.getSteps().size() - done, e.getPlan().getPlacements().size());
        }
    }

    public record ExecutionSummary(
            Long executionId,
            Long loadJobId,
            Long planId,
            Long destinationId,
            ExecutionStatus status,
            String robotId,
            String palletId,
            Progress progress,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt) {

        static ExecutionSummary of(Execution e) {
            return new ExecutionSummary(e.getId(), e.getLoadJob().getId(), e.getPlan().getId(),
                    e.getLoadJob().getDestination().getId(), e.getStatus(), e.getRobotId(), e.getPalletId(),
                    Progress.of(e), e.getStartedAt(), e.getCompletedAt());
        }
    }

    public record StepDto(
            int seq,
            Long boxId,
            StepResult result,
            Vec3CmDto actualPositionCm,
            Integer actualYawDeg,
            BigDecimal positionErrorCm,
            String errorCode,
            OffsetDateTime pickedAt,
            OffsetDateTime placedAt) {

        static StepDto of(ExecutionStep s) {
            return new StepDto(s.getSeq(), s.getBox().getId(), s.getResult(), Vec3CmDto.of(s.getActualPosition()),
                    s.getActualYawDeg(), s.getPositionErrorCm(), s.getErrorCode(), s.getPickedAt(), s.getPlacedAt());
        }
    }

    /** ExecutionSummary fields + placements + steps (openapi ExecutionDetail = allOf). */
    public record ExecutionDetail(
            Long executionId,
            Long loadJobId,
            Long planId,
            Long destinationId,
            ExecutionStatus status,
            String robotId,
            String palletId,
            Progress progress,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            List<PlacementDto> placements,
            List<StepDto> steps) {

        static ExecutionDetail of(Execution e) {
            ExecutionSummary s = ExecutionSummary.of(e);
            return new ExecutionDetail(s.executionId(), s.loadJobId(), s.planId(), s.destinationId(), s.status(),
                    s.robotId(), s.palletId(), s.progress(), s.startedAt(), s.completedAt(),
                    e.getPlan().getPlacements().stream().map(PlacementDto::of).toList(),
                    e.getSteps().stream().map(StepDto::of).toList());
        }
    }
}
