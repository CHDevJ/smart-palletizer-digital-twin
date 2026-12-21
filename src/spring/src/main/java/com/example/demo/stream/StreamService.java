package com.example.demo.stream;

import com.example.demo.common.PageResponse;
import com.example.demo.domain.EventLog;
import com.example.demo.repository.EventLogRepository;
import com.fasterxml.jackson.annotation.JsonRawValue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Server-sent events for the 관제 web (DT-38). Each event gets an increasing id; the last 5 minutes are kept
 * so a reconnecting browser (Last-Event-ID) gets what it missed. Every event is also stored for GET /events (DT-50).
 * shortcut: events live in memory only, so a server restart starts the ids again from 1.
 */
@Slf4j
@Service
public class StreamService {

    static final Duration KEEP = Duration.ofMinutes(5);

    /** @param destinationId null for events that are not about one destination; those go to every subscriber */
    public record Event(long id, String name, Long destinationId, Object data, OffsetDateTime at) {
    }

    private record Subscriber(SseEmitter emitter, Long destinationId) {
        boolean wants(Event e) {
            return destinationId == null || e.destinationId() == null || destinationId.equals(e.destinationId());
        }
    }

    private final Deque<Event> recent = new ArrayDeque<>();
    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private long lastId;
    private final EventLogRepository eventLogRepository;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate newTransaction;

    public StreamService(EventLogRepository eventLogRepository, JsonMapper jsonMapper,
                         PlatformTransactionManager transactionManager) {
        this.eventLogRepository = eventLogRepository;
        this.jsonMapper = jsonMapper;
        this.newTransaction = new TransactionTemplate(transactionManager);
        // publish runs after commit, where a plain save would join the finished transaction and never be written
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** One row of GET /events; data is the same JSON the stream sent. */
    public record EventView(Long id, String type, Long destinationId, @JsonRawValue String data, OffsetDateTime at) {
        static EventView of(EventLog e) {
            return new EventView(e.getId(), e.getType(), e.getDestinationId(), e.getData(), e.getAt());
        }
    }

    /** @param lastEventId the Last-Event-ID header; events after it are sent first */
    public SseEmitter subscribe(Long destinationId, Long lastEventId) {
        SseEmitter emitter = new SseEmitter(0L); // no timeout; the 15 s ping notices closed connections
        Subscriber subscriber = new Subscriber(emitter, destinationId);
        emitter.onCompletion(() -> subscribers.remove(subscriber));
        emitter.onError(e -> subscribers.remove(subscriber));
        synchronized (this) { // no event can slip between the replay and joining the list
            if (lastEventId != null) {
                for (Event e : recent) {
                    if (e.id() > lastEventId && subscriber.wants(e) && !send(subscriber, e)) {
                        return emitter;
                    }
                }
            }
            subscribers.add(subscriber);
        }
        return emitter;
    }

    public synchronized void publish(String name, Long destinationId, Object data) {
        OffsetDateTime now = OffsetDateTime.now();
        Event event = new Event(++lastId, name, destinationId, data, now);
        recent.addLast(event);
        store(event);
        while (!recent.isEmpty() && recent.peekFirst().at().isBefore(now.minus(KEEP))) {
            recent.removeFirst();
        }
        for (Subscriber s : subscribers) {
            if (s.wants(event)) {
                send(s, event);
            }
        }
    }

    /**
     * @param from inclusive, null for no lower bound
     * @param to   exclusive, null for no upper bound
     * @param q    case-insensitive text anywhere in the event data
     */
    public PageResponse<EventView> history(OffsetDateTime from, OffsetDateTime to, Long destinationId, String type,
                                           String q, int page, int size) {
        String pattern = q == null || q.isBlank() ? "%" : "%" + q.toLowerCase(Locale.ROOT) + "%";
        var result = eventLogRepository.search(from == null ? OffsetDateTime.parse("1970-01-01T00:00Z") : from,
                to == null ? OffsetDateTime.parse("9999-01-01T00:00Z") : to, destinationId,
                type == null || type.isBlank() ? null : type, pattern, PageRequest.of(page - 1, size));
        return new PageResponse<>(result.map(EventView::of).getContent(), result.getTotalElements());
    }

    /** A failed write must not stop the live stream; the event is only missing from the history. */
    private void store(Event e) {
        try {
            String data = jsonMapper.writeValueAsString(e.data());
            newTransaction.executeWithoutResult(tx ->
                    eventLogRepository.save(new EventLog(e.name(), e.destinationId(), data, e.at())));
        } catch (RuntimeException ex) {
            log.warn("Could not store event {} {}: {}", e.id(), e.name(), ex.getMessage());
        }
    }

    @Scheduled(fixedRate = 15_000)
    public void ping() {
        for (Subscriber s : subscribers) {
            try {
                s.emitter().send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException e) {
                drop(s);
            }
        }
    }

    private boolean send(Subscriber s, Event e) {
        try {
            s.emitter().send(SseEmitter.event().id(String.valueOf(e.id())).name(e.name()).data(e.data()));
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("SSE subscriber gone: {}", ex.getMessage());
            drop(s);
            return false;
        }
    }

    private void drop(Subscriber s) {
        subscribers.remove(s);
        s.emitter().complete();
    }
}
