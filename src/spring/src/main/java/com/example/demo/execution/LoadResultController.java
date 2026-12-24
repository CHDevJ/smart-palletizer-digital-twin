package com.example.demo.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/load-jobs")
@RequiredArgsConstructor
public class LoadResultController {

    private final ExecutionService executionService;

    @GetMapping("/{loadJobId}/result")
    public LoadResult result(@PathVariable long loadJobId) {
        return executionService.result(loadJobId);
    }
}
