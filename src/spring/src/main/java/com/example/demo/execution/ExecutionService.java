package com.example.demo.execution;

import com.example.demo.common.ApiException;
import com.example.demo.common.PageResponse;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.execution.ExecutionDtos.ExecutionDetail;
import com.example.demo.execution.ExecutionDtos.ExecutionSummary;
import com.example.demo.repository.ExecutionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/** Read-only execution views for the web. Unreal reports progress over WebSocket. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ExecutionService {

    private final ExecutionRepository executionRepository;

    public PageResponse<ExecutionSummary> list(ExecutionStatus status, Long destinationId, int page, int size) {
        var result = executionRepository.search(status, destinationId, PageRequest.of(page - 1, size));
        return new PageResponse<>(result.map(ExecutionSummary::of).getContent(), result.getTotalElements());
    }

    public ExecutionDetail get(long executionId) {
        return executionRepository.findById(executionId).map(ExecutionDetail::of)
                .orElseThrow(() -> ApiException.notFound("EXECUTION_NOT_FOUND", "실행을 찾을 수 없습니다.",
                        Map.of("executionId", executionId)));
    }
}
