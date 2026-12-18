package com.example.demo.plan;

import com.example.demo.common.ApiException;
import com.example.demo.domain.Plan;
import com.example.demo.repository.PlanRepository;
import com.example.demo.stream.WebNotifier;
import org.springframework.beans.factory.annotation.Value;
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
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Map;

/**
 * Pallet pictures of a plan, taken by Unreal for the 관제 comparison view (DT-42, DT-36).
 * Files on the backend PC, not in the DB: {dir}/plan-{planId}-p{palletSeq}.png.
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/pallets/{palletSeq}/image")
public class PlanImageController {

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    private static final int MAX_BYTES = 20 * 1024 * 1024;

    public record PlanImage(Long loadJobId, Long destinationId, Long planId, int palletSeq, int palletCount, String url) {
    }

    private final PlanRepository planRepository;
    private final WebNotifier webNotifier;
    private final Path dir;

    public PlanImageController(PlanRepository planRepository, WebNotifier webNotifier,
                               @Value("${storage.plan-images-dir:storage/plan-images}") String dir) {
        this.planRepository = planRepository;
        this.webNotifier = webNotifier;
        this.dir = Path.of(dir);
    }

    /** Body is the PNG itself (Content-Type image/png); uploading again replaces the picture. */
    @PutMapping(consumes = MediaType.IMAGE_PNG_VALUE)
    @Transactional(readOnly = true)
    public PlanImage upload(@PathVariable long planId, @PathVariable int palletSeq, @RequestBody byte[] png) {
        Plan plan = plan(planId, palletSeq);
        if (png.length > MAX_BYTES || png.length < PNG_SIGNATURE.length
                || !Arrays.equals(Arrays.copyOf(png, PNG_SIGNATURE.length), PNG_SIGNATURE)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "20MB 이하의 PNG 파일이어야 합니다.",
                    Map.of("bytes", png.length));
        }
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "upload-", ".tmp");
            Files.write(tmp, png);
            Files.move(tmp, file(planId, palletSeq), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("saving plan image failed", e);
        }
        PlanImage image = new PlanImage(plan.getLoadJob().getId(), plan.getLoadJob().getDestination().getId(), planId,
                palletSeq, plan.getPalletCount(), "/api/v1/plans/%d/pallets/%d/image".formatted(planId, palletSeq));
        webNotifier.planImage(image.destinationId(), image);
        return image;
    }

    @GetMapping(produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> get(@PathVariable long planId, @PathVariable int palletSeq) throws IOException {
        Path file = file(planId, palletSeq);
        if (!Files.exists(file)) {
            throw ApiException.notFound("IMAGE_NOT_FOUND", "아직 올라온 사진이 없습니다.",
                    Map.of("planId", planId, "palletSeq", palletSeq));
        }
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(Files.readAllBytes(file));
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

    /** Only numbers go into the file name, so a path cannot leave the folder. */
    private Path file(long planId, int palletSeq) {
        return dir.resolve("plan-%d-p%d.png".formatted(planId, palletSeq));
    }
}
