package com.example.demo.plan;

import com.example.demo.common.ApiException;
import com.example.demo.domain.LoadJob;
import com.example.demo.plan.PlanDtos.PlanDetail;
import com.example.demo.plan.PlanDtos.PlanList;
import com.example.demo.plan.PlanDtos.PlanRequestAccepted;
import com.example.demo.plan.PlanDtos.PlanSummary;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.repository.PlanRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class PlanService {

    private final LoadJobRepository loadJobRepository;
    private final PlanRepository planRepository;
    private final ApplicationEventPublisher events;

    /** POST /load-jobs/{id}/plans: drops existing plans and starts a new round (before confirm only). */
    @Transactional
    public PlanRequestAccepted requestPlans(long loadJobId) {
        LoadJob job = findJob(loadJobId);
        if (job.isConfirmedOrLater()) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_ALREADY_CONFIRMED", "이미 확정된 적재 작업입니다.",
                    Map.of("loadJobId", loadJobId, "status", job.getStatus().name()));
        }
        startPlanning(job);
        return new PlanRequestAccepted(job.getId(), job.getStatus());
    }

    /** Must run inside a transaction; the algorithm call happens after it commits. */
    public void startPlanning(LoadJob job) {
        planRepository.deleteByLoadJobId(job.getId());
        int requestNo = job.startPlanning();
        events.publishEvent(new PlanRequestedEvent(job.getId(), requestNo));
    }

    @Transactional(readOnly = true)
    public PlanList list(long loadJobId) {
        LoadJob job = findJob(loadJobId);
        var items = planRepository.findByLoadJobIdOrderByStrategyAsc(loadJobId).stream()
                .map(PlanSummary::of)
                .toList();
        return new PlanList(job.getId(), job.getStatus(), job.getPlanErrorCode(), items);
    }

    @Transactional(readOnly = true)
    public PlanDetail get(long planId) {
        return planRepository.findById(planId)
                .map(PlanDetail::of)
                .orElseThrow(() -> ApiException.notFound("PLAN_NOT_FOUND", "적재안을 찾을 수 없습니다.",
                        Map.of("planId", planId)));
    }

    private LoadJob findJob(long loadJobId) {
        return loadJobRepository.findById(loadJobId)
                .orElseThrow(() -> ApiException.notFound("LOAD_JOB_NOT_FOUND", "적재 작업을 찾을 수 없습니다.",
                        Map.of("loadJobId", loadJobId)));
    }
}
