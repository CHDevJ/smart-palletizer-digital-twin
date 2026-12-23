package com.example.demo.plan;

import com.example.demo.common.ApiException;
import com.example.demo.common.PngStore;
import com.example.demo.domain.Plan;
import com.example.demo.repository.PlanRepository;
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

/**
 * Stacking scenes of a plan pallet (DT-63, DT-51): on plan.preview Unreal puts the boxes on one by one and takes a
 * JPG after each, saved as JOB_PLAN_P_S.jpg. {step} is how many boxes are on the pallet in that scene (1 to the
 * pallet's box count), so the web builds the addresses from the plan without a list. The last scene looks like the
 * pallet picture ({@link PlanImageController}). No SSE: a scene is asked for after its pallet picture arrives.
 * File plan-{planId}-p{palletSeq}-s{step}.jpg.
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/pallets/{palletSeq}/steps/{step}/image")
public class PlanStepImageController {

    public record PlanStepImage(Long planId, int palletSeq, int step, int boxCount, String url) {
    }

    private final PlanRepository planRepository;
    private final PngStore store;

    public PlanStepImageController(PlanRepository planRepository, PngStore store) {
        this.planRepository = planRepository;
        this.store = store;
    }

    /** Body is the JPG itself (Content-Type image/jpeg); uploading again replaces the scene. */
    @PutMapping(consumes = MediaType.IMAGE_JPEG_VALUE)
    @Transactional(readOnly = true)
    public PlanStepImage upload(@PathVariable long planId, @PathVariable int palletSeq, @PathVariable int step,
                                @RequestBody byte[] jpg) {
        int boxCount = boxCount(planId, palletSeq, step);
        store.saveJpeg(file(planId, palletSeq, step), jpg);
        return new PlanStepImage(planId, palletSeq, step, boxCount,
                "/api/v1/plans/%d/pallets/%d/steps/%d/image".formatted(planId, palletSeq, step));
    }

    @GetMapping(produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> get(@PathVariable long planId, @PathVariable int palletSeq, @PathVariable int step)
            throws IOException {
        return store.get(file(planId, palletSeq, step), Map.of("planId", planId, "palletSeq", palletSeq, "step", step));
    }

    /** @return boxes on the pallet; 404 PLAN_NOT_FOUND, 400 PALLET_NOT_IN_PLAN or STEP_NOT_IN_PALLET */
    private int boxCount(long planId, int palletSeq, int step) {
        Plan plan = planRepository.findById(planId)
                .orElseThrow(() -> ApiException.notFound("PLAN_NOT_FOUND", "적재안을 찾을 수 없습니다.",
                        Map.of("planId", planId)));
        if (palletSeq < 1 || palletSeq > plan.getPalletCount()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PALLET_NOT_IN_PLAN", "이 적재안에 없는 파레트 번호입니다.",
                    Map.of("planId", planId, "palletSeq", palletSeq, "palletCount", plan.getPalletCount()));
        }
        int boxCount = plan.placementsOn(palletSeq).size();
        if (step < 1 || step > boxCount) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "STEP_NOT_IN_PALLET", "이 파레트의 상자 수를 벗어난 장면 번호입니다.",
                    Map.of("planId", planId, "palletSeq", palletSeq, "step", step, "boxCount", boxCount));
        }
        return boxCount;
    }

    private static String file(long planId, int palletSeq, int step) {
        return "plan-%d-p%d-s%d.jpg".formatted(planId, palletSeq, step);
    }
}
