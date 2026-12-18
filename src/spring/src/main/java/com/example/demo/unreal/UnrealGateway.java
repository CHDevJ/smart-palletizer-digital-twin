package com.example.demo.unreal;

import com.example.demo.unreal.UnrealDtos.Envelope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The Unreal connection. Messages sent while Unreal is offline are dropped;
 * on reconnect, hello re-sends every unfinished execution.assign.
 */
// shortcut: one Unreal session, no 5s re-send of unacked messages and no 15s ping; add if Unreal drops messages.
@Slf4j
@Component
public class UnrealGateway {

    private final JsonMapper jsonMapper;
    private final AtomicReference<WebSocketSession> session = new AtomicReference<>();
    private final AtomicLong msgSeq = new AtomicLong();
    /** destinationId -> robotId, from hello. */
    private final Map<Long, String> robots = new ConcurrentHashMap<>();

    public UnrealGateway(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public boolean connected() {
        WebSocketSession current = session.get();
        return current != null && current.isOpen();
    }

    public void send(String type, Object data) {
        WebSocketSession current = session.get();
        if (current == null || !current.isOpen()) {
            log.debug("Unreal not connected, dropping {}", type);
            return;
        }
        String msgId = "be-%06d".formatted(msgSeq.incrementAndGet());
        try {
            String json = jsonMapper.writeValueAsString(new Envelope<>(type, msgId,
                    OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS), data));
            current.sendMessage(new TextMessage(json));
        } catch (IOException | RuntimeException e) {
            log.warn("Sending {} to Unreal failed: {}", type, e.getMessage());
        }
    }

    void attach(WebSocketSession newSession) {
        // HTTP threads and the planning worker send concurrently; raw sessions are not thread-safe.
        WebSocketSession old = session.getAndSet(new ConcurrentWebSocketSessionDecorator(newSession, 10_000, 1 << 20));
        if (old != null && old.isOpen()) {
            log.info("New Unreal connection {}, closing {}", newSession.getId(), old.getId());
            try {
                old.close(CloseStatus.NORMAL);
            } catch (IOException ignored) {
                // already gone
            }
        }
    }

    void detach(WebSocketSession closed) {
        session.updateAndGet(cur -> cur != null && cur.getId().equals(closed.getId()) ? null : cur);
    }

    void registerRobot(Long destinationId, String robotId) {
        if (destinationId != null && robotId != null) {
            robots.put(destinationId, robotId);
        }
    }

    String robotId(Long destinationId) {
        return robots.get(destinationId);
    }
}
