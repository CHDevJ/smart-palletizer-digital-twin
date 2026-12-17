package com.example.demo.loadjob;

import com.example.demo.common.ApiDtos.SizeCmDto;
import com.example.demo.domain.Box;
import com.example.demo.domain.Handling;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.LoadJobStatus;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class LoadJobDtos {

    private LoadJobDtos() {
    }

    public record CreateLoadJobRequest(
            @NotNull Long destinationId,
            List<Long> boxIds,
            Long palletTypeId) {
    }

    public record ConfirmRequest(@NotNull Long planId, String confirmedBy, String memo) {
    }

    public record ConfirmResult(
            Long loadJobId,
            LoadJobStatus status,
            Long confirmedPlanId,
            Long executionId,
            OffsetDateTime confirmedAt) {
    }

    public record LoadJobSummary(
            Long loadJobId,
            Long destinationId,
            Long palletTypeId,
            LoadJobStatus status,
            LoadJobCreatedBy createdBy,
            OffsetDateTime createdAt,
            long boxCount,
            Long confirmedPlanId,
            Long executionId,
            String planErrorCode) {

        static LoadJobSummary of(LoadJob job, long boxCount, Long executionId) {
            return new LoadJobSummary(job.getId(), job.getDestination().getId(), job.getPalletType().getId(),
                    job.getStatus(), job.getCreatedBy(), job.getCreatedAt(), boxCount,
                    job.getConfirmedPlan() == null ? null : job.getConfirmedPlan().getId(),
                    executionId, job.getPlanErrorCode());
        }
    }

    public record LoadJobBox(
            Long boxId,
            String trackingNo,
            SizeCmDto sizeCm,
            BigDecimal weightKg,
            List<Handling> handling,
            String meshCode) {

        static LoadJobBox of(Box box) {
            var shipment = box.getShipment();
            return new LoadJobBox(box.getId(), box.getTrackingNo(),
                    SizeCmDto.of(box.getMeasured() != null ? box.getMeasured() : box.getNominal()),
                    shipment == null ? null : shipment.getWeightKg(),
                    shipment == null ? List.of() : shipment.getHandling().stream().sorted().toList(),
                    box.getMeshCode());
        }
    }

    /** LoadJobSummary fields + boxes (openapi LoadJob = allOf). */
    public record LoadJobDetail(
            Long loadJobId,
            Long destinationId,
            Long palletTypeId,
            LoadJobStatus status,
            LoadJobCreatedBy createdBy,
            OffsetDateTime createdAt,
            long boxCount,
            Long confirmedPlanId,
            Long executionId,
            String planErrorCode,
            List<LoadJobBox> boxes) {

        static LoadJobDetail of(LoadJobSummary s, List<LoadJobBox> boxes) {
            return new LoadJobDetail(s.loadJobId(), s.destinationId(), s.palletTypeId(), s.status(),
                    s.createdBy(), s.createdAt(), s.boxCount(), s.confirmedPlanId(), s.executionId(),
                    s.planErrorCode(), boxes);
        }
    }
}
