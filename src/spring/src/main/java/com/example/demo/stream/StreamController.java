package com.example.demo.stream;

import com.example.demo.common.PageResponse;
import com.example.demo.stream.StreamService.EventView;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.OffsetDateTime;

@Validated
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class StreamController {

    private final StreamService streamService;

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam(required = false) Long destinationId,
                             @RequestHeader(name = "Last-Event-ID", required = false) Long lastEventId) {
        return streamService.subscribe(destinationId, lastEventId);
    }

    /** 이벤트 기록: what /stream sent, newest first (DT-50). */
    @GetMapping("/events")
    public PageResponse<EventView> events(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(required = false) Long destinationId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
        return streamService.history(from, to, destinationId, type, q, page, size);
    }
}
