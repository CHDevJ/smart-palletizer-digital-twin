package com.example.demo.plan;

import com.example.demo.plan.PlanDtos.PlanDetail;
import com.example.demo.plan.PlanDtos.PlanList;
import com.example.demo.plan.PlanDtos.PlanRequestAccepted;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class PlanController {

    private final PlanService planService;

    @PostMapping("/load-jobs/{loadJobId}/plans")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PlanRequestAccepted requestPlans(@PathVariable long loadJobId) {
        return planService.requestPlans(loadJobId);
    }

    @GetMapping("/load-jobs/{loadJobId}/plans")
    public PlanList list(@PathVariable long loadJobId) {
        return planService.list(loadJobId);
    }

    @GetMapping("/plans/{planId}")
    public PlanDetail get(@PathVariable long planId) {
        return planService.get(planId);
    }
}
