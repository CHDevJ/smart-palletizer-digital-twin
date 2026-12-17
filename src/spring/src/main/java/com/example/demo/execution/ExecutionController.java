package com.example.demo.execution;

import com.example.demo.common.PageResponse;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.execution.ExecutionDtos.ExecutionDetail;
import com.example.demo.execution.ExecutionDtos.ExecutionSummary;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/executions")
@RequiredArgsConstructor
public class ExecutionController {

    private final ExecutionService executionService;

    @GetMapping
    public PageResponse<ExecutionSummary> list(@RequestParam(required = false) ExecutionStatus status,
                                               @RequestParam(required = false) Long destinationId,
                                               @RequestParam(defaultValue = "1") @Min(1) int page,
                                               @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return executionService.list(status, destinationId, page, size);
    }

    @GetMapping("/{executionId}")
    public ExecutionDetail get(@PathVariable long executionId) {
        return executionService.get(executionId);
    }
}
