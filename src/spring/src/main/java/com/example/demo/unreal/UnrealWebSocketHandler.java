package com.example.demo.unreal;

import com.example.demo.execution.ExecutionDtos.Progress;
import com.example.demo.unreal.UnrealDtos.Ack;
import com.example.demo.unreal.UnrealDtos.AckError;
import com.example.demo.unreal.UnrealDtos.ExecutionCompleted;
import com.example.demo.unreal.UnrealDtos.ExecutionStarted;
import com.example.demo.unreal.UnrealDtos.Hello;
import com.example.demo.unreal.UnrealDtos.PalletSwapped;
import com.example.demo.unreal.UnrealDtos.Inbound;
import com.example.demo.unreal.UnrealDtos.StepReport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/** ws://<server>/ws/unreal. Every message except ack gets an ack back. */
@Slf4j
@Component
public class UnrealWebSocketHandler extends TextWebSocketHandler {

    private final UnrealGateway gateway;
    private final UnrealInboundService inbound;
    private final JsonMapper jsonMapper;

    public UnrealWebSocketHandler(UnrealGateway gateway, UnrealInboundService inbound, JsonMapper jsonMapper) {
        this.gateway = gateway;
        this.inbound = inbound;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("Unreal connected: {}", session.getId());
        gateway.attach(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("Unreal disconnected: {} {}", session.getId(), status);
        gateway.detach(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Inbound in;
        try {
            in = jsonMapper.readValue(message.getPayload(), Inbound.class);
        } catch (JacksonException e) {
            log.warn("Unreadable message from Unreal: {}", e.getOriginalMessage());
            gateway.send("ack", new Ack(null, false, null, new AckError("BAD_MESSAGE", "not a JSON message")));
            return;
        }
        if ("ack".equals(in.type())) {
            return; // shortcut: acks are not tracked; a refused execution.assign (ROBOT_BUSY) is sent again after pallet.swapped or hello, track acks if other messages need retries
        }
        List<UnrealNotifier.Outbound> resend = List.of();
        Ack ack;
        try {
            Progress progress = null;
            switch (in.type() == null ? "" : in.type()) {
                case "hello" -> resend = inbound.hello(data(in, Hello.class));
                case "execution.started" -> inbound.started(data(in, ExecutionStarted.class));
                case "step.result" -> progress = inbound.step(data(in, StepReport.class));
                case "execution.completed" -> progress = inbound.completed(data(in, ExecutionCompleted.class));
                case "pallet.swapped" -> inbound.palletSwapped(data(in, PalletSwapped.class));
                // shortcut: acked only; buffer reconciliation is not done yet. pallet.shot: the picture itself comes by HTTP
                case "state.snapshot", "pallet.shot" -> {
                }
                default -> throw new UnrealException("UNKNOWN_TYPE", "unknown type " + in.type());
            }
            ack = new Ack(in.msgId(), true, progress, null);
        } catch (UnrealException e) {
            log.warn("Unreal {} {} rejected: {} {}", in.type(), in.msgId(), e.getCode(), e.getMessage());
            ack = new Ack(in.msgId(), false, null, new AckError(e.getCode(), e.getMessage()));
        } catch (JacksonException e) {
            ack = new Ack(in.msgId(), false, null, new AckError("BAD_MESSAGE", "invalid data for " + in.type()));
        } catch (RuntimeException e) {
            log.error("Handling Unreal {} {} failed", in.type(), in.msgId(), e);
            ack = new Ack(in.msgId(), false, null, new AckError("INTERNAL_ERROR", "server error"));
        }
        gateway.send("ack", ack);
        resend.forEach(m -> gateway.send(m.type(), m.data()));
    }

    private <T> T data(Inbound in, Class<T> type) {
        JsonNode data = in.data();
        if (data == null || data.isNull()) {
            throw new UnrealException("BAD_MESSAGE", "data is required");
        }
        return jsonMapper.treeToValue(data, type);
    }
}
