package com.example.demo.loadjob;

import com.example.demo.stream.WebNotifier;
import com.example.demo.common.ApiException;
import com.example.demo.common.PageResponse;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Execution;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Plan;
import com.example.demo.loadjob.LoadJobDtos.ConfirmRequest;
import com.example.demo.loadjob.LoadJobDtos.ConfirmResult;
import com.example.demo.loadjob.LoadJobDtos.CreateLoadJobRequest;
import com.example.demo.loadjob.LoadJobDtos.LoadJobBox;
import com.example.demo.loadjob.LoadJobDtos.LoadJobDetail;
import com.example.demo.loadjob.LoadJobDtos.LoadJobSummary;
import com.example.demo.plan.PlanService;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.repository.PalletTypeRepository;
import com.example.demo.repository.PlanRepository;
import com.example.demo.unreal.UnrealNotifier;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Load job = one pallet. Created automatically when a destination buffer is full,
 * or manually from the web. Planning starts right after creation in both cases.
 */
@Service
@RequiredArgsConstructor
public class LoadJobService {

    private final LoadJobRepository loadJobRepository;
    private final DestinationRepository destinationRepository;
    private final PalletTypeRepository palletTypeRepository;
    private final BoxRepository boxRepository;
    private final ExecutionRepository executionRepository;
    private final PlanRepository planRepository;
    private final PlanService planService;
    private final UnrealNotifier unrealNotifier;
    private final WebNotifier webNotifier;

    @Transactional
    public LoadJobDetail createManual(CreateLoadJobRequest request) {
        Destination destination = destinationRepository.findById(request.destinationId())
                .orElseThrow(() -> ApiException.notFound("DESTINATION_NOT_FOUND", "도착지를 찾을 수 없습니다.",
                        Map.of("destinationId", request.destinationId())));
        PalletType palletType = request.palletTypeId() == null ? destination.getPalletType()
                : palletTypeRepository.findById(request.palletTypeId())
                .orElseThrow(() -> ApiException.notFound("PALLET_TYPE_NOT_FOUND", "팔레트 규격을 찾을 수 없습니다.",
                        Map.of("palletTypeId", request.palletTypeId())));

        // Simulation (DT-34): plan every registered box of the destination that no other job has taken.
        List<Box> free = boxRepository.findByDestinationIdAndLoadJobIsNullAndStatusInOrderByIdAsc(
                destination.getId(), List.of(BoxStatus.EXPECTED, BoxStatus.BUFFERED));
        List<Box> boxes = request.boxIds() == null || request.boxIds().isEmpty()
                ? free
                : pick(free, request.boxIds());
        if (boxes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NO_BOXES", "시뮬레이션할 상자가 없습니다.",
                    Map.of("destinationId", destination.getId()));
        }
        LoadJob job = loadJobRepository.save(new LoadJob(destination, palletType, LoadJobCreatedBy.MANUAL));
        boxes.forEach(box -> box.assignTo(job));
        job.getBoxes().addAll(boxes);
        planService.startPlanning(job);
        webNotifier.loadJobCreated(job);
        return detail(job);
    }

    private static List<Box> pick(List<Box> free, List<Long> boxIds) {
        Set<Long> wanted = new HashSet<>(boxIds);
        List<Box> picked = free.stream().filter(b -> wanted.contains(b.getId())).toList();
        if (picked.size() != wanted.size()) {
            Set<Long> missing = new HashSet<>(wanted);
            picked.forEach(b -> missing.remove(b.getId()));
            throw new ApiException(HttpStatus.BAD_REQUEST, "BOX_NOT_AVAILABLE",
                    "이 도착지에 없거나 이미 다른 적재 작업에 들어간 상자가 있습니다.",
                    Map.of("boxIds", missing.stream().sorted().toList()));
        }
        return picked;
    }

    // shortcut: confirmedBy/memo are not stored; add when the web shows who confirmed.
    @Transactional
    public ConfirmResult confirm(long loadJobId, ConfirmRequest request) {
        LoadJob job = findForUpdate(loadJobId);
        if (job.isConfirmedOrLater()) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_ALREADY_CONFIRMED", "이미 확정되었거나 취소된 적재 작업입니다.",
                    statusDetails(job));
        }
        if (job.getStatus() != LoadJobStatus.PLANNED) {
            throw new ApiException(HttpStatus.CONFLICT, "PLANS_NOT_READY", "적재안이 아직 준비되지 않았습니다.",
                    statusDetails(job));
        }
        Plan plan = planRepository.findById(request.planId())
                .orElseThrow(() -> ApiException.notFound("PLAN_NOT_FOUND", "적재안을 찾을 수 없습니다.",
                        Map.of("planId", request.planId())));
        if (!plan.getLoadJob().getId().equals(job.getId())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLAN_NOT_IN_JOB", "이 적재 작업의 적재안이 아닙니다.",
                    Map.of("loadJobId", loadJobId, "planId", request.planId()));
        }
        if (plan.getPalletCount() == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_EMPTY", "놓을 수 있는 상자가 없는 적재안입니다.",
                    Map.of("planId", plan.getId()));
        }
        job.confirm(plan);
        LocalDate today = LocalDate.now();
        // highest number, not a count: cancel deletes executions
        // shortcut: text order is right up to 99 pallets per line a day, and two confirms for one destination at the
        // same moment can still share IDs (the lock is per job); sort numerically / lock the destination if either happens
        String prefix = Execution.palletIdPrefix(today, job.getDestination().getCode());
        int lastToday = executionRepository.findTopByPalletIdStartingWithOrderByPalletIdDesc(prefix)
                .map(e -> Integer.parseInt(e.getPalletId().substring(prefix.length()))).orElse(0);
        List<Execution> executions = new ArrayList<>();
        for (int pallet = 1; pallet <= plan.getPalletCount(); pallet++) {
            executions.add(executionRepository.save(new Execution(job, plan, pallet, today, lastToday)));
        }
        unrealNotifier.confirmed(executions.get(0));
        webNotifier.planConfirmed(job, plan, executions);
        return new ConfirmResult(job.getId(), job.getStatus(), plan.getId(), executions.get(0).getId(),
                job.getConfirmedAt());
    }

    /** Before execution starts: boxes go back to the buffer. Cancelling twice returns the same result. */
    @Transactional
    public LoadJobSummary cancel(long loadJobId) {
        LoadJob job = findForUpdate(loadJobId);
        switch (job.getStatus()) {
            case CANCELLED -> {
                return summary(job);
            }
            case EXECUTING, COMPLETED, FAILED -> throw new ApiException(HttpStatus.CONFLICT,
                    "EXECUTION_IN_PROGRESS", "실행이 이미 시작된 적재 작업은 취소할 수 없습니다.", statusDetails(job));
            default -> {
            }
        }
        List<Execution> executions = executionRepository.findByLoadJobIdOrderByPalletSeqAsc(job.getId());
        if (executions.stream().anyMatch(e -> e.getStatus() != ExecutionStatus.READY)) {
            throw new ApiException(HttpStatus.CONFLICT, "EXECUTION_IN_PROGRESS",
                    "실행이 이미 시작된 적재 작업은 취소할 수 없습니다.", statusDetails(job));
        }
        executionRepository.deleteAll(executions);
        // only pallet 1 was assigned to Unreal
        unrealNotifier.cancelled(job.getId(), executions.isEmpty() ? null : executions.get(0).getId());
        boxRepository.findByLoadJobIdOrderByIdAsc(job.getId()).forEach(Box::release);
        job.getBoxes().clear();
        job.changeStatus(LoadJobStatus.CANCELLED);
        webNotifier.loadJobCancelled(job);
        return summary(job);
    }

    private LoadJob findForUpdate(long loadJobId) {
        return loadJobRepository.findWithLockById(loadJobId)
                .orElseThrow(() -> ApiException.notFound("LOAD_JOB_NOT_FOUND", "적재 작업을 찾을 수 없습니다.",
                        Map.of("loadJobId", loadJobId)));
    }

    private static Map<String, Object> statusDetails(LoadJob job) {
        return Map.of("loadJobId", job.getId(), "status", job.getStatus().name());
    }

    @Transactional(readOnly = true)
    public PageResponse<LoadJobSummary> list(LoadJobStatus status, Long destinationId, int page, int size) {
        Page<LoadJob> result = loadJobRepository.search(status, destinationId, PageRequest.of(page - 1, size));
        return new PageResponse<>(result.map(this::summary).getContent(), result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public LoadJobDetail get(long loadJobId) {
        return detail(find(loadJobId));
    }

    LoadJob find(long loadJobId) {
        return loadJobRepository.findById(loadJobId)
                .orElseThrow(() -> ApiException.notFound("LOAD_JOB_NOT_FOUND", "적재 작업을 찾을 수 없습니다.",
                        Map.of("loadJobId", loadJobId)));
    }

    private LoadJobSummary summary(LoadJob job) {
        Long executionId = executionRepository.findByLoadJobIdOrderByPalletSeqAsc(job.getId()).stream()
                .findFirst().map(Execution::getId).orElse(null);
        return LoadJobSummary.of(job, boxRepository.countByLoadJobId(job.getId()), executionId);
    }

    private LoadJobDetail detail(LoadJob job) {
        List<LoadJobBox> boxes = boxRepository.findByLoadJobIdOrderByIdAsc(job.getId()).stream()
                .map(LoadJobBox::of)
                .toList();
        return LoadJobDetail.of(summary(job), boxes);
    }
}
