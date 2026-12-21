package com.example.demo.box;

import com.example.demo.common.ApiException;
import com.example.demo.common.PngStore;
import com.example.demo.domain.Box;
import com.example.demo.repository.BoxRepository;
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
import java.util.Locale;
import java.util.Map;

/**
 * Pictures of a rejected or re-measured box, taken by Unreal at the end of the line (DT-45). File box-{boxId}-{kind}.png.
 * A box can have both. Accepted in any box status: the picture arrives late.
 */
@RestController
@RequestMapping("/api/v1/boxes/{boxId}/images/{kind:reject|remeasure}")
public class BoxImageController {

    /** @param destinationId null when the QR could not be read */
    public record BoxImage(Long boxId, Long destinationId, String kind, String url) {
    }

    private final BoxRepository boxRepository;
    private final WebNotifier webNotifier;
    private final PngStore store;

    public BoxImageController(BoxRepository boxRepository, WebNotifier webNotifier, PngStore store) {
        this.boxRepository = boxRepository;
        this.webNotifier = webNotifier;
        this.store = store;
    }

    @PutMapping(consumes = MediaType.IMAGE_PNG_VALUE)
    @Transactional(readOnly = true)
    public BoxImage upload(@PathVariable long boxId, @PathVariable String kind, @RequestBody byte[] png) {
        Box box = boxRepository.findById(boxId)
                .orElseThrow(() -> ApiException.notFound("BOX_NOT_FOUND", "상자를 찾을 수 없습니다.", Map.of("boxId", boxId)));
        store.save(file(boxId, kind), png);
        Long destinationId = box.getDestination() == null ? null : box.getDestination().getId();
        BoxImage image = new BoxImage(boxId, destinationId, kind.toUpperCase(Locale.ROOT),
                "/api/v1/boxes/%d/images/%s".formatted(boxId, kind));
        webNotifier.image("box.image", destinationId, image);
        return image;
    }

    @GetMapping(produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> get(@PathVariable long boxId, @PathVariable String kind) throws IOException {
        return store.get(file(boxId, kind), Map.of("boxId", boxId, "kind", kind));
    }

    private static String file(long boxId, String kind) {
        return "box-%d-%s.png".formatted(boxId, kind);
    }
}
