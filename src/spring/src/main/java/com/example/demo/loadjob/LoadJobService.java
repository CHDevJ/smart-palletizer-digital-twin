package com.example.demo.loadjob;

import com.example.demo.common.ApiException;
import com.example.demo.common.PageResponse;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Execution;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.PalletType;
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
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    private final PlanService planService;

    @Transactional
    public LoadJobDetail createManual(CreateLoadJobRequest request) {
        Destination destination = destinationRepository.findById(request.destinationId())
                .orElseThrow(() -> ApiException.notFound("DESTINATION_NOT_FOUND", "도착지를 찾을 수 없습니다.",
                        Map.of("destinationId", request.destinationId())));
        PalletType palletType = request.palletTypeId() == null ? destination.getPalletType()
                : palletTypeRepository.findById(request.palletTypeId())
                .orElseThrow(() -> ApiException.notFound("PALLET_TYPE_NOT_FOUND", "팔레트 규격을 찾을 수 없습니다.",
                        Map.of("palletTypeId", request.palletTypeId())));

        List<Box> buffered = boxRepository.findByDestinationIdAndStatusOrderByMeasuredAtAscIdAsc(
                destination.getId(), BoxStatus.BUFFERED);
        List<Box> boxes = request.boxIds() == null || request.boxIds().isEmpty()
                ? buffered
                : pickFromBuffer(buffered, request.boxIds());
        if (boxes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BUFFER_EMPTY", "버퍼에 상자가 없습니다.",
                    Map.of("destinationId", destination.getId()));
        }
        LoadJob job = create(destination, palletType, boxes, LoadJobCreatedBy.MANUAL);
        return detail(job);
    }

    /** Called by the buffer when it is full. */
    @Transactional
    public LoadJob createAuto(Destination destination, List<Box> boxes) {
        return create(destination, destination.getPalletType(), boxes, LoadJobCreatedBy.AUTO);
    }

    private LoadJob create(Destination destination, PalletType palletType, List<Box> boxes,
                           LoadJobCreatedBy createdBy) {
        LoadJob job = loadJobRepository.save(new LoadJob(destination, palletType, createdBy));
        boxes.forEach(box -> box.assignTo(job));
        job.getBoxes().addAll(boxes);
        planService.startPlanning(job);
        return job;
    }

    private static List<Box> pickFromBuffer(List<Box> buffered, List<Long> boxIds) {
        Set<Long> wanted = new HashSet<>(boxIds);
        List<Box> picked = buffered.stream().filter(b -> wanted.contains(b.getId())).toList();
        if (picked.size() != wanted.size()) {
            Set<Long> missing = new HashSet<>(wanted);
            picked.forEach(b -> missing.remove(b.getId()));
            throw new ApiException(HttpStatus.BAD_REQUEST, "BOX_NOT_IN_BUFFER",
                    "이 도착지 버퍼에 없는 상자가 있습니다.", Map.of("boxIds", missing.stream().sorted().toList()));
        }
        return picked;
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
        Long executionId = executionRepository.findByLoadJobId(job.getId()).map(Execution::getId).orElse(null);
        return LoadJobSummary.of(job, boxRepository.countByLoadJobId(job.getId()), executionId);
    }

    private LoadJobDetail detail(LoadJob job) {
        List<LoadJobBox> boxes = boxRepository.findByLoadJobIdOrderByIdAsc(job.getId()).stream()
                .map(LoadJobBox::of)
                .toList();
        return LoadJobDetail.of(summary(job), boxes);
    }
}
