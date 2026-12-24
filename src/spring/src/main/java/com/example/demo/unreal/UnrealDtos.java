package com.example.demo.unreal;

import com.example.demo.common.ApiDtos.Vec3CmDto;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.RemeasureReason;
import com.example.demo.domain.StepResult;
import com.example.demo.domain.Strategy;
import com.example.demo.execution.ExecutionDtos.Progress;
import com.example.demo.plan.PlanDtos.PlacementDto;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** Messages on /ws/unreal. Format: docs/websocket-unreal.md. String values sent to Unreal are ASCII only. */
public final class UnrealDtos {

    private UnrealDtos() {
    }

    /** Every frame: {"type", "msgId", "sentAt", "data"}. */
    public record Envelope<T>(String type, String msgId, OffsetDateTime sentAt, T data) {
    }

    // ----- backend -> Unreal -----

    /** @param nominalCm QR size, long side on the same axis as sizeCm; null when the QR could not be read (DT-87) */
    public record BoxSpawn(Long boxId, String trackingNo, Long destinationId, String destinationCode,
                           String meshCode, Vec3CmDto sizeCm, Vec3CmDto nominalCm, BoxStatus status,
                           RemeasureReason reason) {
    }

    public record PlanPreview(Long loadJobId, Long destinationId, List<PreviewCell> cells) {
    }

    public record PreviewCell(String cell, Long planId, Strategy strategy, int palletCount,
                              List<PlacementDto> placements) {
    }

    /** plan.preview.clear */
    public record LoadJobRef(Long loadJobId) {
    }

    public record PalletSize(BigDecimal lengthCm, BigDecimal widthCm) {
    }

    public record ExecutionAssign(Long executionId, Long loadJobId, Long planId, Strategy strategy,
                                  Long destinationId, String robotId, String palletId, int palletSeq,
                                  int palletCount, PalletSize pallet, List<PlacementDto> placements) {
    }

    /**
     * Place this box now; the server picked it because the boxes under it are placed.
     * Carries the spot too, because a re-plan can move it from what execution.assign said.
     */
    public record StepAssign(Long executionId, int seq, Long boxId, Vec3CmDto sizeCm, Vec3CmDto positionCm,
                             int yawDeg) {
    }

    /** @param nextPalletId null after the last pallet of the plan */
    public record PalletSwapRequest(Long destinationId, Long executionId, String palletId, String nextPalletId) {
    }

    public record ExecutionCancel(Long executionId, String reasonCode) {
    }

    public record Ack(String replyTo, boolean ok, Progress progress, AckError error) {
    }

    public record AckError(String code, String message) {
    }

    // ----- Unreal -> backend -----

    public record Inbound(String type, String msgId, JsonNode data) {
    }

    public record Hello(String clientId, List<Robot> robots, Long runningExecutionId, Integer lastReportedSeq) {
    }

    public record Robot(String robotId, Long destinationId) {
    }

    public record PalletSwapped(Long destinationId, Long executionId, String removedPalletId, String newPalletId,
                                String forkliftId) {
    }

    public record ExecutionStarted(Long executionId, String robotId, String palletId) {
    }

    public record StepReport(Long executionId, Integer seq, Long boxId, StepResult result,
                             Vec3CmDto actualPositionCm, Integer actualYawDeg,
                             OffsetDateTime pickedAt, OffsetDateTime placedAt, String errorCode) {
    }

    /** finalStackHeightCm is accepted but not stored (no column yet). */
    public record ExecutionCompleted(Long executionId, ExecutionStatus result, BigDecimal finalStackHeightCm) {
    }
}
