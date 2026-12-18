package com.example.demo.comparison;

import com.example.demo.comparison.ComparisonService.Comparison;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/load-jobs")
@RequiredArgsConstructor
public class ComparisonController {

    private final ComparisonService comparisonService;

    @GetMapping("/{loadJobId}/comparison")
    public Comparison compare(@PathVariable long loadJobId) {
        return comparisonService.compare(loadJobId);
    }
}
