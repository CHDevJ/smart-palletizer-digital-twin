package com.example.demo.box;

import com.example.demo.box.BoxDtos.BoxView;
import com.example.demo.box.BoxDtos.ExcludeRequest;
import com.example.demo.box.BoxDtos.MeasurementCreate;
import com.example.demo.box.BoxDtos.MeasurementResult;
import com.example.demo.common.PageResponse;
import com.example.demo.domain.BoxStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/boxes")
@RequiredArgsConstructor
public class BoxController {

    private final BoxService boxService;

    /** 201 for a new measurement, 200 when the tracking number was already measured OK. */
    @PostMapping("/measurements")
    public ResponseEntity<MeasurementResult> measure(@Valid @RequestBody MeasurementCreate request) {
        BoxService.Measured measured = boxService.measure(request);
        return ResponseEntity.status(measured.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(measured.result());
    }

    @GetMapping
    public PageResponse<BoxView> list(@RequestParam(required = false) Long destinationId,
                                      @RequestParam(required = false) BoxStatus status,
                                      @RequestParam(defaultValue = "1") @Min(1) int page,
                                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return boxService.list(status, destinationId, page, size);
    }

    @GetMapping("/{boxId}")
    public BoxView get(@PathVariable long boxId) {
        return boxService.get(boxId);
    }

    /** 관제 화면: this planned box is the QR-unreadable reject; exclude it and re-plan around its spot. */
    @PostMapping("/{boxId}/exclude")
    public BoxView exclude(@PathVariable long boxId, @Valid @RequestBody ExcludeRequest request) {
        return boxService.exclude(boxId, request.rejectBoxId());
    }
}
