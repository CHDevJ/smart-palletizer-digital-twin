package com.example.demo.plan;

import com.example.demo.common.ApiException;
import com.example.demo.common.PngStore;
import com.example.demo.domain.Plan;
import com.example.demo.repository.PlanRepository;
import com.example.demo.stream.WebNotifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

/** Pallet pictures of a plan, taken by Unreal for the 관제 comparison view (DT-42, DT-36). File plan-{planId}-p{palletSeq}.png. */
@RestController
@RequestMapping("/api/v1/plans/{planId}/pallets/{palletSeq}/image")
public class PlanImageController {

    public record PlanImage(Long loadJobId, Long destinationId, Long planId, int palletSeq, int palletCount, String url) {
    }

    private final PlanRepository planRepository;
    private final WebNotifier webNotifier;
    private final PngStore store;

    public PlanImageController(PlanRepository planRepository, WebNotifier webNotifier, PngStore store) {
        this.planRepository = planRepository;
        this.webNotifier = webNotifier;
        this.store = store;
    }

    /** Body is the PNG itself (Content-Type image/png); uploading again replaces the picture. */
    @PutMapping(consumes = MediaType.IMAGE_PNG_VALUE)
    @Transactional(readOnly = true)
    public PlanImage upload(@PathVariable long planId, @PathVariable int palletSeq, @RequestBody byte[] png) {
        Plan plan = plan(planId, palletSeq);
        store.save(file(planId, palletSeq), png);
        PlanImage image = new PlanImage(plan.getLoadJob().getId(), plan.getLoadJob().getDestination().getId(), planId,
                palletSeq, plan.getPalletCount(), "/api/v1/plans/%d/pallets/%d/image".formatted(planId, palletSeq));
        webNotifier.image("plan.image", image.destinationId(), image);
        return image;
    }

    @GetMapping(produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> get(@PathVariable long planId, @PathVariable int palletSeq) throws IOException {
        return store.get(file(planId, palletSeq), Map.of("planId", planId, "palletSeq", palletSeq));
    }

    private Plan plan(long planId, int palletSeq) {
        Plan plan = planRepository.findById(planId)
                .orElseThrow(() -> ApiException.notFound("PLAN_NOT_FOUND", "적재안을 찾을 수 없습니다.",
                        Map.of("planId", planId)));
        if (palletSeq < 1 || palletSeq > plan.getPalletCount()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PALLET_NOT_IN_PLAN", "이 적재안에 없는 파레트 번호입니다.",
                    Map.of("planId", planId, "palletSeq", palletSeq, "palletCount", plan.getPalletCount()));
        }
        return plan;
    }

    private static String file(long planId, int palletSeq) {
        return "plan-%d-p%d.png".formatted(planId, palletSeq);
    }
}
