package com.example.demo.loadjob;

import com.example.demo.common.PageResponse;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.loadjob.LoadJobDtos.ConfirmRequest;
import com.example.demo.loadjob.LoadJobDtos.ConfirmResult;
import com.example.demo.loadjob.LoadJobDtos.CreateLoadJobRequest;
import com.example.demo.loadjob.LoadJobDtos.LoadJobDetail;
import com.example.demo.loadjob.LoadJobDtos.LoadJobSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/load-jobs")
@RequiredArgsConstructor
public class LoadJobController {

    private final LoadJobService loadJobService;

    @GetMapping
    public PageResponse<LoadJobSummary> list(@RequestParam(required = false) LoadJobStatus status,
                                             @RequestParam(required = false) Long destinationId,
                                             @RequestParam(defaultValue = "1") @Min(1) int page,
                                             @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return loadJobService.list(status, destinationId, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public LoadJobDetail create(@Valid @RequestBody CreateLoadJobRequest request) {
        return loadJobService.createManual(request);
    }

    @GetMapping("/{loadJobId}")
    public LoadJobDetail get(@PathVariable long loadJobId) {
        return loadJobService.get(loadJobId);
    }

    @PostMapping("/{loadJobId}/confirm")
    public ConfirmResult confirm(@PathVariable long loadJobId, @Valid @RequestBody ConfirmRequest request) {
        return loadJobService.confirm(loadJobId, request);
    }

    @PostMapping("/{loadJobId}/cancel")
    public LoadJobSummary cancel(@PathVariable long loadJobId) {
        return loadJobService.cancel(loadJobId);
    }
}
