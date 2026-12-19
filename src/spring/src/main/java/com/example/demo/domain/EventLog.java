package com.example.demo.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/** Every event sent on GET /stream, kept for the 이벤트 기록 screen (GET /events, DT-50). */
@Entity
@Table(name = "event_log", indexes = @Index(name = "idx_event_log_at", columnList = "at"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EventLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** SSE event name, e.g. box.updated */
    @Column(nullable = false, length = 40)
    private String type;

    /** Null for events that are not about one destination. */
    @Column(name = "destination_id")
    private Long destinationId;

    /** The SSE data as JSON. */
    @Column(nullable = false, columnDefinition = "text")
    private String data;

    @Column(nullable = false)
    private OffsetDateTime at;

    public EventLog(String type, Long destinationId, String data, OffsetDateTime at) {
        this.type = type;
        this.destinationId = destinationId;
        this.data = data;
        this.at = at;
    }
}
