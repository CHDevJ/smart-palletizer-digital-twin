package com.example.demo.execution;

import com.example.demo.common.ApiException;
import com.example.demo.common.PngStore;
import com.example.demo.domain.Execution;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.stream.WebNotifier;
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
 * Picture of a loaded pallet, taken by Unreal on pallet.swap.request (DT-45). File execution-{executionId}.png.
 * Accepted in any execution status: the picture can arrive before the execution is finished.
 */
@RestController
@RequestMapping("/api/v1/executions/{executionId}/image")
public class ExecutionImageController {

    public record ExecutionImage(Long executionId, Long destinationId, String palletId, int palletSeq, String url) {
    }

    private final ExecutionRepository executionRepository;
    private final WebNotifier webNotifier;
    private final PngStore store;

    public ExecutionImageController(ExecutionRepository executionRepository, WebNotifier webNotifier, PngStore store) {
        this.executionRepository = executionRepository;
        this.webNotifier = webNotifier;
        this.store = store;
    }

    @PutMapping(consumes = MediaType.IMAGE_PNG_VALUE)
    @Transactional(readOnly = true)
    public ExecutionImage upload(@PathVariable long executionId, @RequestBody byte[] png) {
        Execution e = executionRepository.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("EXECUTION_NOT_FOUND", "실행을 찾을 수 없습니다.",
                        Map.of("executionId", executionId)));
        store.save(file(executionId), png);
        ExecutionImage image = new ExecutionImage(executionId, e.getLoadJob().getDestination().getId(),
                e.getPalletId(), e.getPalletSeq(), "/api/v1/executions/%d/image".formatted(executionId));
        webNotifier.image("execution.image", image.destinationId(), image);
        return image;
    }

    @GetMapping(produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> get(@PathVariable long executionId) throws IOException {
        return store.get(file(executionId), Map.of("executionId", executionId));
    }

    private static String file(long executionId) {
        return "execution-%d.png".formatted(executionId);
    }
}
