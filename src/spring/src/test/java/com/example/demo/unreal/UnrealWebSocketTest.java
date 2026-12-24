package com.example.demo.unreal;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmDtos;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.plan.PlanFlowTest;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.LoadJobRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Drives /ws/unreal with a fake Unreal session: preview, assign, step.assign per arriving box, pallet swap, cancel. Destinations W1~W4. */
@SpringBootTest
@AutoConfigureMockMvc
class UnrealWebSocketTest {

    @Autowired MockMvcTester mvc;
    @Autowired UnrealWebSocketHandler handler;
    @Autowired JsonMapper jsonMapper;
    @Autowired DestinationRepository destinationRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired BoxRepository boxRepository;
    @MockitoBean AlgorithmClient algorithmClient;

    final List<JsonNode> sent = new CopyOnWriteArrayList<>();
    WebSocketSession session;
    int ueSeq;

    @BeforeEach
    void connect() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> PlanFlowTest.fakeResponse(inv.getArgument(0)));
        session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("fake-unreal");
        when(session.isOpen()).thenReturn(true);
        doAnswer(inv -> sent.add(jsonMapper.readTree(((WebSocketMessage<?>) inv.getArgument(0)).getPayload().toString())))
                .when(session).sendMessage(any());
        handler.afterConnectionEstablished(session);
    }

    @AfterEach
    void disconnect() {
        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
    }

    @Test
    void boxesArePlacedOneByOneAsTheyArrive() throws Exception {
        Destination w1 = destination("W1");
        long jobId = plannedJob("W1", "7201", 3);

        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        assertThat(preview.at("/data/cells")).hasSize(3);
        assertThat(preview.at("/data/cells/0/cell").asString()).isEqualTo("CellA");
        assertThat(preview.at("/data/cells/0/palletCount").asInt()).isEqualTo(1);
        assertThat(preview.at("/data/cells/0/placements/0/palletSeq").asInt()).isEqualTo(1);
        assertThat(preview.at("/msgId").asString()).startsWith("be-");

        sent.clear();
        JsonNode helloAck = receive("hello", "{\"clientId\":\"unreal-sim-01\",\"robots\":[{\"robotId\":\"robot-w1\",\"destinationId\":"
                + w1.getId() + "}]}");
        assertThat(helloAck.at("/data/ok").asBoolean()).isTrue();
        // reconnect before confirmation: the preview comes again so Unreal can take the plan pictures (DT-45)
        assertThat(find(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId)
                .orElseThrow().at("/data/cells")).hasSize(3);

        long executionId = confirm(jobId, preview.at("/data/cells/1/planId").asLong());
        assertThat(find(m -> type(m, "plan.preview.clear") && m.at("/data/loadJobId").asLong() == jobId)).isPresent();
        JsonNode assign = find(m -> type(m, "execution.assign") && m.at("/data/executionId").asLong() == executionId)
                .orElseThrow();
        assertThat(assign.at("/data/robotId").asString()).isEqualTo("robot-w1");
        assertThat(assign.at("/data/strategy").asString()).isEqualTo("B");
        assertThat(assign.at("/data/placements")).hasSize(3);
        assertThat(assign.at("/data/pallet/lengthCm").isNumber()).isTrue();
        assertThat(assign.at("/data/palletSeq").asInt()).isEqualTo(1);
        assertThat(assign.at("/data/palletCount").asInt()).isEqualTo(1);
        String palletId = assign.at("/data/palletId").asString();
        assertThat(palletId).isEqualTo("PLT-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-W1-01");

        // reconnect: hello sends the unfinished assign again
        sent.clear();
        receive("hello", "{\"clientId\":\"unreal-sim-01\",\"robots\":[]}");
        assertThat(find(m -> type(m, "execution.assign") && m.at("/data/executionId").asLong() == executionId)).isPresent();
        assertThat(find(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId)).isEmpty();

        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId
                + ",\"robotId\":\"robot-w1\",\"palletId\":\"PLT-1\"}"))).isTrue();
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.EXECUTING);
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/cancel", jobId).exchange()).hasStatus(409);
        assertThat(stepAssigns(executionId)).isEmpty(); // no box has arrived yet

        // boxes arrive in reverse order; the robot gets one box at a time
        JsonNode p1 = assign.at("/data/placements/0"), p2 = assign.at("/data/placements/1"), p3 = assign.at("/data/placements/2");
        measureOk(p3.at("/boxId").asLong());
        assertThat(lastStepAssign(executionId).at("/data/seq").asInt()).isEqualTo(3);
        measureOk(p2.at("/boxId").asLong());
        measureOk(p1.at("/boxId").asLong());
        assertThat(stepAssigns(executionId)).hasSize(1);

        assertThat(errorCode(receive("step.result", step(executionId, 1, p1.at("/boxId").asLong(), "PLACED", null))))
                .isEqualTo("STEP_NOT_ASSIGNED");
        double x = p3.at("/positionCm/x").asDouble() + 0.3;
        double y = p3.at("/positionCm/y").asDouble() + 0.4;
        JsonNode stepAck = receive("step.result", step(executionId, 3, p3.at("/boxId").asLong(), "PLACED",
                "\"actualPositionCm\":{\"x\":" + x + ",\"y\":" + y + ",\"z\":" + p3.at("/positionCm/z").asDouble() + "}"));
        assertThat(ok(stepAck)).isTrue();
        assertThat(stepAck.at("/data/progress/done").asInt()).isEqualTo(1);
        assertThat(stepAck.at("/data/progress/total").asInt()).isEqualTo(3);
        assertThat(lastStepAssign(executionId).at("/data/seq").asInt()).isEqualTo(1); // lowest seq that can go

        assertThat(errorCode(receive("step.result", step(executionId, 3, p3.at("/boxId").asLong(), "PLACED", null))))
                .isEqualTo("STEP_ALREADY_REPORTED");
        assertThat(errorCode(receive("step.result", step(executionId, 1, 999999, "PLACED", null))))
                .isEqualTo("BOX_MISMATCH");
        assertThat(ok(receive("step.result", step(executionId, 1, p1.at("/boxId").asLong(),
                "FAILED", "\"errorCode\":\"GRIP_FAILED\"")))).isTrue();
        assertThat(lastStepAssign(executionId).at("/data/seq").asInt()).isEqualTo(2);
        assertThat(errorCode(receive("execution.completed", "{\"executionId\":" + executionId
                + ",\"result\":\"COMPLETED\"}"))).isEqualTo("EXECUTION_NOT_FINISHED");
        assertThat(ok(receive("step.result", step(executionId, 2, p2.at("/boxId").asLong(), "PLACED", null)))).isTrue();

        // every box is accounted for: the server finishes the pallet and asks for a swap
        JsonNode swap = find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == executionId)
                .orElseThrow();
        assertThat(swap.at("/data/palletId").asString()).isEqualTo(palletId);
        assertThat(swap.at("/data/nextPalletId").isNull()).isTrue();
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);
        assertThat(ok(receive("execution.completed", "{\"executionId\":" + executionId + ",\"result\":\"COMPLETED\"}"))).isTrue();
        assertThat(boxRepository.countByDestinationIdAndStatus(w1.getId(), BoxStatus.PLACED)).isEqualTo(2);
        assertThat(boxRepository.countByDestinationIdAndStatus(w1.getId(), BoxStatus.FAILED)).isEqualTo(1);
        MvcTestResult metrics = mvc.get().uri("/api/v1/metrics?destinationId={id}", w1.getId()).exchange();
        assertThat(metrics).bodyJson().extractingPath("$.loading.palletsCompleted").isEqualTo(1);
        assertThat(metrics).bodyJson().extractingPath("$.loading.boxesPlaced").isEqualTo(2);
        assertThat(metrics).bodyJson().extractingPath("$.loading.plannedPallets").isEqualTo(1);
        assertThat(metrics).bodyJson().extractingPath("$.loading.averageFillRatePct").isEqualTo(50.0);
        assertThat(metrics).bodyJson().extractingPath("$.loading.averagePalletSec").isNotNull();

        MvcTestResult detail = mvc.get().uri("/api/v1/executions/{id}", executionId).exchange();
        assertThat(detail).hasStatusOk();
        assertThat(detail).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(detail).bodyJson().extractingPath("$.palletId").isEqualTo(palletId); // not Unreal's "PLT-1"
        assertThat(detail).bodyJson().extractingPath("$.steps[?(@.seq == 3)].positionErrorCm").asArray().containsExactly(0.5);
        assertThat(detail).bodyJson().extractingPath("$.steps[?(@.seq == 1)].errorCode").asArray().containsExactly("GRIP_FAILED");

        assertThat(errorCode(receive("execution.started", "{\"executionId\":999999}"))).isEqualTo("EXECUTION_NOT_FOUND");
        assertThat(errorCode(receive("pallet.explode", "{}"))).isEqualTo("UNKNOWN_TYPE");
        assertThat(ok(receive("pallet.shot", "{\"loadJobId\":1,\"planId\":3,\"palletNo\":1,\"palletCount\":1}"))).isTrue();
        assertThat(errorCode(receive("step.result", null))).isEqualTo("BAD_MESSAGE");
        handler.handleMessage(session, new TextMessage("not json"));
        assertThat(sent.get(sent.size() - 1).at("/data/error/code").asString()).isEqualTo("BAD_MESSAGE");
    }

    /** Plan: box 1 on the floor, box 2 on top of box 1, box 3 on the floor right next to box 1 (same height). */
    @Test
    void boxOnTopWaitsForItsSupportAndIsReplannedWhenTheSupportIsRejected() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            if (!r.fixed().isEmpty()) { // re-plan: box 2 moves onto box 3, still hanging 1/3 over the hole of box 1
                return new AlgorithmDtos.PlanResponse(r.loadJobId(), List.of(new AlgorithmDtos.Plan(r.modes().get(0),
                        List.of(new AlgorithmDtos.Placement(1, r.boxes().get(0).boxId(), 20, 0, 10, 30, 20, 10, 0)),
                        List.of(), new AlgorithmDtos.Metrics(0.3, 10.0, 1.0, 0.1, 80), false)));
            }
            long b1 = r.boxes().get(0).boxId(), b2 = r.boxes().get(1).boxId(), b3 = r.boxes().get(2).boxId();
            List<AlgorithmDtos.Plan> plans = r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode, List.of(
                    new AlgorithmDtos.Placement(1, b1, 0, 0, 0, 30, 20, 10, 0),
                    new AlgorithmDtos.Placement(2, b2, 0, 0, 10, 30, 20, 10, 0),
                    new AlgorithmDtos.Placement(3, b3, 30, 0, 0, 30, 20, 10, 0)),
                    List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)).toList();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), plans);
        }).when(algorithmClient).plan(any());
        Destination w3 = destination("W3");
        long jobId = plannedJob("W3", "7203", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode placements = preview.at("/data/cells/0/placements");
        long b1 = placements.get(0).at("/boxId").asLong(), b2 = placements.get(1).at("/boxId").asLong(),
                b3 = placements.get(2).at("/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue(); // re-sent

        measureOk(b2);
        assertThat(stepAssigns(executionId)).isEmpty(); // box 1 under it is not placed yet
        measureOk(b3);
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b3);
        assertThat(ok(receive("step.result", step(executionId, 3, b3, "PLACED", null)))).isTrue();
        assertThat(stepAssigns(executionId)).hasSize(1);

        // box 1 is rejected: box 2 lost its support, is re-planned onto box 3 and sent with its new spot.
        // The rejected box under part of its new spot must not count as a support it waits for.
        assertThat(measure(b1, "REJECT", "\"SIZE_MISMATCH\"")).hasStatus(201);
        assertThat(boxRepository.findById(b1).orElseThrow().getStatus()).isEqualTo(BoxStatus.REJECTED);
        JsonNode moved = lastStepAssign(executionId);
        assertThat(moved.at("/data/boxId").asLong()).isEqualTo(b2);
        assertThat(moved.at("/data/positionCm/x").asDouble()).isEqualTo(35.0);
        assertThat(moved.at("/data/positionCm/z").asDouble()).isEqualTo(10.0);
        assertThat(ok(receive("step.result", step(executionId, 2, b2, "PLACED", null)))).isTrue();

        assertThat(find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == executionId)).isPresent();
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);
        MvcTestResult detail = mvc.get().uri("/api/v1/executions/{id}", executionId).exchange();
        assertThat(detail).bodyJson().extractingPath("$.steps[?(@.seq == 1)].errorCode").asArray().containsExactly("BOX_REJECTED");
        assertThat(detail).bodyJson().extractingPath("$.placements[?(@.seq == 2)].positionCm.x").asArray().containsExactly(35.0);
        assertThat(boxRepository.countByDestinationIdAndStatus(w3.getId(), BoxStatus.PLACED)).isEqualTo(2);
    }

    @Test
    void measuredSizeWithinToleranceKeepsTheSpotAndLiftsTheBoxOnTop() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            long b1 = r.boxes().get(0).boxId(), b2 = r.boxes().get(1).boxId();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    List.of(new AlgorithmDtos.Placement(1, b1, 0, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(2, b2, 0, 0, 10, 30, 20, 10, 0)),
                    List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
        long jobId = plannedJob("WA", "7231", 2);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        long b1 = preview.at("/data/cells/0/placements/0/boxId").asLong();
        long b2 = preview.at("/data/cells/0/placements/1/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        // 0.4 cm wider and 0.6 cm taller than the QR size: same spot, measured size
        assertThat(measure(b1, "OK", "null", "{\"w\":30.4,\"d\":20,\"h\":10.6}")).hasStatus(201);
        JsonNode first = lastStepAssign(executionId);
        assertThat(first.at("/data/boxId").asLong()).isEqualTo(b1);
        assertThat(first.at("/data/sizeCm/x").asDouble()).isEqualTo(30.4);
        assertThat(first.at("/data/sizeCm/z").asDouble()).isEqualTo(10.6);
        assertThat(first.at("/data/positionCm/x").asDouble()).isEqualTo(15.0);
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();

        // the box on top rests on the measured height, not the planned 10 cm
        measureOk(b2);
        JsonNode top = lastStepAssign(executionId);
        assertThat(top.at("/data/boxId").asLong()).isEqualTo(b2);
        assertThat(top.at("/data/positionCm/z").asDouble()).isEqualTo(10.6);
        assertThat(top.at("/data/sizeCm/x").asDouble()).isEqualTo(30.2);
    }

    @Test
    void measuredSizeBeyondToleranceIsReplanned() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            AlgorithmDtos.BoxIn first = r.boxes().get(0);
            if (!r.fixed().isEmpty()) { // re-plan with the measured size, next to the box that stays
                return new AlgorithmDtos.PlanResponse(r.loadJobId(), List.of(new AlgorithmDtos.Plan(r.modes().get(0),
                        List.of(new AlgorithmDtos.Placement(1, first.boxId(), 0, 30, 0,
                                first.w().doubleValue(), first.l().doubleValue(), first.h().doubleValue(), 0)),
                        List.of(), new AlgorithmDtos.Metrics(0.3, 10.0, 1.0, 0.1, 80), false)));
            }
            List<AlgorithmDtos.Placement> row = new java.util.ArrayList<>(); // simulation and to-be: a row of boxes
            for (AlgorithmDtos.BoxIn b : r.boxes()) {
                row.add(new AlgorithmDtos.Placement(row.size() + 1, b.boxId(), 31 * row.size(), 0, 0,
                        b.w().doubleValue(), b.l().doubleValue(), b.h().doubleValue(), 0));
            }
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    row, List.of(), new AlgorithmDtos.Metrics(0.3, 10.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
        long jobId = plannedJob("WB", "7232", 2);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        long b1 = preview.at("/data/cells/0/placements/0/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        // QR said 30 cm, measured twice at 33 cm (vision sends OK with the measured size)
        assertThat(measure(b1, "OK", "null", "{\"w\":33,\"d\":20,\"h\":10}")).hasStatus(201);
        JsonNode moved = lastStepAssign(executionId);
        assertThat(moved.at("/data/boxId").asLong()).isEqualTo(b1);
        assertThat(moved.at("/data/sizeCm/x").asDouble()).isEqualTo(33.0);
        assertThat(moved.at("/data/positionCm/y").asDouble()).isEqualTo(40.0);

        // as-is still puts the measured box on the spot planned from the QR size: 1.5 cm off the pallet edge
        MvcTestResult comparison = mvc.get().uri("/api/v1/load-jobs/{id}/comparison", jobId).exchange();
        assertThat(comparison).hasStatusOk();
        assertThat(comparison).bodyJson().extractingPath("$.asIs.problemBoxIds").asArray().containsExactly((int) b1);
    }

    @Test
    void boxOnSupportsOfDifferentHeightsWaitsForBothAndRestsOnTheHigher() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            if (!r.fixed().isEmpty()) {
                throw new AssertionError("nothing should be re-planned");
            }
            long b1 = r.boxes().get(0).boxId(), b2 = r.boxes().get(1).boxId(), b3 = r.boxes().get(2).boxId();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    List.of(new AlgorithmDtos.Placement(1, b1, 0, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(2, b2, 31, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(3, b3, 15, 0, 10, 30, 20, 10, 0)), // across boxes 1 and 2
                    List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
        long jobId = plannedJob("WC", "7233", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        long b1 = preview.at("/data/cells/0/placements/0/boxId").asLong();
        long b2 = preview.at("/data/cells/0/placements/1/boxId").asLong();
        long b3 = preview.at("/data/cells/0/placements/2/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        // box 1 is 0.6 cm taller than planned and placed; box 2 has not come, so box 3 must wait for it
        assertThat(measure(b1, "OK", "null", "{\"w\":30,\"d\":20,\"h\":10.6}")).hasStatus(201);
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();
        measureOk(b3);
        assertThat(stepAssigns(executionId)).hasSize(1);

        measureOk(b2);
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b2);
        assertThat(ok(receive("step.result", step(executionId, 2, b2, "PLACED", null)))).isTrue();
        JsonNode top = lastStepAssign(executionId);
        assertThat(top.at("/data/boxId").asLong()).isEqualTo(b3);
        assertThat(top.at("/data/positionCm/x").asDouble()).isEqualTo(30.0); // same spot (center), not re-planned
        assertThat(top.at("/data/positionCm/z").asDouble()).isEqualTo(10.6);
    }

    /** Box 3 lies across boxes 1 and 2. Once they differ in height it rests on the higher one, whichever that is. */
    @Test
    void boxLoweredWithItsSupportDoesNotSinkIntoTheBoxNextToIt() throws Exception {
        planBoxAcrossTwo();
        long jobId = plannedJob("WF", "7251", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode p = preview.at("/data/cells/0/placements");
        long b1 = p.get(0).at("/boxId").asLong(), b2 = p.get(1).at("/boxId").asLong(), b3 = p.get(2).at("/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        assertThat(measure(b2, "OK", "null", "{\"w\":30,\"d\":20,\"h\":9.8}")).hasStatus(201);
        assertThat(ok(receive("step.result", step(executionId, 2, b2, "PLACED", null)))).isTrue();
        assertThat(measure(b1, "OK", "null", "{\"w\":30,\"d\":20,\"h\":9.6}")).hasStatus(201); // lower than box 2
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();
        measureOk(b3);
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b3);
        assertThat(lastStepAssign(executionId).at("/data/positionCm/z").asDouble()).isEqualTo(9.8);
    }

    /** Box 2 comes late and lower than box 1, so box 3 does not touch it; box 3 still hangs over its spot. */
    @Test
    void boxHangingOverALateBoxWaitsForIt() throws Exception {
        planBoxAcrossTwo();
        long jobId = plannedJob("WG", "7252", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode p = preview.at("/data/cells/0/placements");
        long b1 = p.get(0).at("/boxId").asLong(), b2 = p.get(1).at("/boxId").asLong(), b3 = p.get(2).at("/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        assertThat(measure(b1, "OK", "null", "{\"w\":30,\"d\":20,\"h\":10.2}")).hasStatus(201);
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();
        measureOk(b3);
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b1); // box 3 waits
        assertThat(measure(b2, "OK", "null", "{\"w\":30,\"d\":20,\"h\":10.3}")).hasStatus(201); // higher than box 1 after all
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b2);
        assertThat(ok(receive("step.result", step(executionId, 2, b2, "PLACED", null)))).isTrue();
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b3);
        assertThat(lastStepAssign(executionId).at("/data/positionCm/z").asDouble()).isEqualTo(10.3);
    }

    /** Box 2 is rejected: box 3 still has enough of box 1 under it and rests on its real top, not at box 2's height. */
    @Test
    void boxThatKeepsEnoughSupportDropsToItWhenTheHigherOneIsRejected() throws Exception {
        planBoxAcrossTwo();
        long jobId = plannedJob("WH", "7253", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode p = preview.at("/data/cells/0/placements");
        long b1 = p.get(0).at("/boxId").asLong(), b2 = p.get(1).at("/boxId").asLong(), b3 = p.get(2).at("/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        assertThat(measure(b1, "OK", "null", "{\"w\":30,\"d\":20,\"h\":9.6}")).hasStatus(201);
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();
        assertThat(measure(b2, "REJECT", "\"SIZE_MISMATCH\"")).hasStatus(201);
        measureOk(b3);
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b3);
        assertThat(lastStepAssign(executionId).at("/data/positionCm/z").asDouble()).isEqualTo(9.6);
        verify(algorithmClient, never()).plan(argThat(r -> r != null && r.loadJobId() == jobId && !r.fixed().isEmpty()));
    }

    /** Stack of three, the middle one is rejected: the top box is re-planned, not dropped a whole layer onto box 1. */
    @Test
    void boxWhoseOnlySupportIsRejectedIsReplannedInsteadOfDropped() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            if (!r.fixed().isEmpty()) {
                return new AlgorithmDtos.PlanResponse(r.loadJobId(), List.of(new AlgorithmDtos.Plan(r.modes().get(0),
                        List.of(new AlgorithmDtos.Placement(1, r.boxes().get(0).boxId(), 60, 0, 0, 30, 20, 10, 0)),
                        List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)));
            }
            long b1 = r.boxes().get(0).boxId(), b2 = r.boxes().get(1).boxId(), b3 = r.boxes().get(2).boxId();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    List.of(new AlgorithmDtos.Placement(1, b1, 0, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(2, b2, 0, 0, 10, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(3, b3, 0, 0, 20, 30, 20, 10, 0)),
                    List.of(), new AlgorithmDtos.Metrics(0.3, 30.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
        long jobId = plannedJob("WI", "7254", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode p = preview.at("/data/cells/0/placements");
        long b1 = p.get(0).at("/boxId").asLong(), b2 = p.get(1).at("/boxId").asLong(), b3 = p.get(2).at("/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        measureOk(b1);
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();
        assertThat(measure(b2, "REJECT", "\"SIZE_MISMATCH\"")).hasStatus(201);
        measureOk(b3);
        assertThat(lastStepAssign(executionId).at("/data/boxId").asLong()).isEqualTo(b3);
        assertThat(lastStepAssign(executionId).at("/data/positionCm/x").asDouble()).isEqualTo(75.0);
        assertThat(lastStepAssign(executionId).at("/data/positionCm/z").asDouble()).isEqualTo(0.0);
    }

    /** Boxes 1 and 2 side by side, box 3 across both and mostly on box 1; a re-plan keeps its spot on the highest box. */
    private void planBoxAcrossTwo() {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            if (!r.fixed().isEmpty()) { // re-plan: same spot, on the highest box under it
                double top = r.fixed().stream().mapToDouble(f -> f.z().add(f.h()).doubleValue()).max().orElse(0);
                return new AlgorithmDtos.PlanResponse(r.loadJobId(), List.of(new AlgorithmDtos.Plan(r.modes().get(0),
                        List.of(new AlgorithmDtos.Placement(1, r.boxes().get(0).boxId(), 10, 0, top, 30, 20, 10, 0)),
                        List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)));
            }
            long b1 = r.boxes().get(0).boxId(), b2 = r.boxes().get(1).boxId(), b3 = r.boxes().get(2).boxId();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    List.of(new AlgorithmDtos.Placement(1, b1, 0, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(2, b2, 31, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(3, b3, 10, 0, 10, 30, 20, 10, 0)),
                    List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
    }

    @Test
    void boxPlannedOnPctHeightGridRestsOnTheRealTopWithoutReplan() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            if (!r.fixed().isEmpty()) {
                throw new AssertionError("nothing should be re-planned");
            }
            long b1 = r.boxes().get(0).boxId(), b2 = r.boxes().get(1).boxId();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    List.of(new AlgorithmDtos.Placement(1, b1, 0, 0, 0, 30, 20, 10, 0),
                            new AlgorithmDtos.Placement(2, b2, 0, 0, 10.6, 30, 20, 10, 0)), // PCT: height rounded up
                    List.of(), new AlgorithmDtos.Metrics(0.3, 20.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
        long jobId = plannedJob("WD", "7234", 2);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        long b1 = preview.at("/data/cells/0/placements/0/boxId").asLong();
        long b2 = preview.at("/data/cells/0/placements/1/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();

        measureOk(b2);
        assertThat(stepAssigns(executionId)).isEmpty(); // still waits for the box 0.6 cm under it
        measureOk(b1);
        assertThat(ok(receive("step.result", step(executionId, 1, b1, "PLACED", null)))).isTrue();
        JsonNode top = lastStepAssign(executionId);
        assertThat(top.at("/data/boxId").asLong()).isEqualTo(b2);
        assertThat(top.at("/data/positionCm/z").asDouble()).isEqualTo(10.0);
    }

    @Test
    void nextPalletIsAssignedAfterTheSwap() throws Exception {
        long jobId = plannedJob("W4", "7204", 12); // the fake algorithm takes 10 per pallet
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        assertThat(preview.at("/data/cells/0/palletCount").asInt()).isEqualTo(2);
        for (JsonNode p : preview.at("/data/cells/0/placements")) {
            measureOk(p.at("/boxId").asLong()); // everything has arrived before loading starts
        }
        long first = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + first + "}"))).isTrue();
        placeEverything(first, 10);

        JsonNode swap = find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == first).orElseThrow();
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(swap.at("/data/palletId").asString()).isEqualTo("PLT-" + today + "-W4-01");
        assertThat(swap.at("/data/nextPalletId").asString()).isEqualTo("PLT-" + today + "-W4-02");
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.EXECUTING);

        assertThat(ok(receive("pallet.swapped", "{\"executionId\":" + first + ",\"removedPalletId\":\"PLT-" + today
                + "-W4-01\",\"newPalletId\":\"PLT-" + today + "-W4-02\"}"))).isTrue();
        JsonNode next = find(m -> type(m, "execution.assign") && m.at("/data/palletSeq").asInt() == 2
                && m.at("/data/loadJobId").asLong() == jobId).orElseThrow();
        assertThat(next.at("/data/placements")).hasSize(2);
        long second = next.at("/data/executionId").asLong();
        assertThat(ok(receive("execution.started", "{\"executionId\":" + second + "}"))).isTrue();
        placeEverything(second, 2);
        assertThat(find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == second)
                .orElseThrow().at("/data/nextPalletId").isNull()).isTrue();
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);
    }

    @Test
    void nextJobOfTheLineIsAssignedAfterThePreviousJobsLastSwap() throws Exception {
        destinationRepository.save(new Destination("W8", "test W8", 6, // room for both jobs' boxes
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long job1 = plannedJob("W8", "7208", 3);
        JsonNode preview1 = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == job1);
        for (JsonNode p : preview1.at("/data/cells/0/placements")) {
            measureOk(p.at("/boxId").asLong());
        }
        long first = confirm(job1, preview1.at("/data/cells/0/planId").asLong());

        // confirmed while the line has a job: Unreal answers this assign with ROBOT_BUSY
        long job2 = plannedJob("W8", "7218", 3);
        JsonNode preview2 = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == job2);
        long queued = confirm(job2, preview2.at("/data/cells/0/planId").asLong());
        assertThat(assignsOf(queued)).isEqualTo(1);

        // reconnect: only the line's first job is assigned again
        receive("hello", "{\"clientId\":\"unreal-sim-01\",\"robots\":[]}");
        assertThat(assignsOf(first)).isEqualTo(2);
        assertThat(assignsOf(queued)).isEqualTo(1);

        assertThat(ok(receive("execution.started", "{\"executionId\":" + first + "}"))).isTrue();
        placeEverything(first, 3);
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(ok(receive("pallet.swapped", "{\"executionId\":" + first + ",\"removedPalletId\":\"PLT-" + today
                + "-W8-01\",\"newPalletId\":null}"))).isTrue();
        assertThat(assignsOf(queued)).isEqualTo(2);
    }

    /**
     * Pallet 1 takes box 1 with box 2 on it, pallet 2 box 3. Box 1 is rejected and box 2 fits neither pallet 1
     * nor (when nextHasRoom is false) pallet 2: it must be loaded on a later pallet instead of being skipped.
     */
    private long[] confirmJobWithFullPallet(String code, String prefix, boolean nextHasRoom) throws Exception {
        java.util.concurrent.atomic.AtomicInteger replans = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            var metrics = new AlgorithmDtos.Metrics(0.3, 10.0, 1.0, 0.1, 80);
            List<Long> ids = r.boxes().stream().map(AlgorithmDtos.BoxIn::boxId).toList();
            if (ids.size() == 3) {
                return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(
                        mode, List.of(new AlgorithmDtos.Placement(1, ids.get(0), 0, 0, 0, 30, 20, 10, 0),
                        new AlgorithmDtos.Placement(2, ids.get(1), 0, 0, 10, 30, 20, 10, 0)),
                        List.of(ids.get(2)), metrics, true)).toList());
            }
            boolean pallet1 = r.fixed().isEmpty() && replans.get() == 0 && confirmedJobs.contains(r.loadJobId());
            boolean pallet2 = !r.fixed().isEmpty();
            if (confirmedJobs.contains(r.loadJobId())) {
                replans.incrementAndGet();
            }
            if (pallet1 || pallet2 && !nextHasRoom) {
                throw new com.example.demo.algorithm.AlgorithmException("PLAN_INFEASIBLE", "no room");
            }
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), List.of(new AlgorithmDtos.Plan(r.modes().get(0),
                    List.of(new AlgorithmDtos.Placement(1, ids.get(0), pallet2 ? 40 : 0, 0, 0, 30, 20, 10, 0)),
                    List.of(), metrics, false)));
        }).when(algorithmClient).plan(any());
        long jobId = plannedJob(code, prefix, 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode p = preview.at("/data/cells/0/placements");
        confirmedJobs.add(jobId);
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        return new long[]{jobId, executionId, p.get(0).at("/boxId").asLong(), p.get(1).at("/boxId").asLong(),
                p.get(2).at("/boxId").asLong()};
    }

    private final java.util.Set<Long> confirmedJobs = new java.util.HashSet<>();

    private JsonNode swapAndStartNext(long executionId, long jobId, int palletSeq) throws Exception {
        assertThat(ok(receive("pallet.swapped", "{\"executionId\":" + executionId + "}"))).isTrue();
        JsonNode next = find(m -> type(m, "execution.assign") && m.at("/data/loadJobId").asLong() == jobId
                && m.at("/data/palletSeq").asInt() == palletSeq).orElseThrow();
        assertThat(ok(receive("execution.started", "{\"executionId\":" + next.at("/data/executionId").asLong() + "}"))).isTrue();
        return next;
    }

    @Test
    void boxWithoutASpotGoesToTheNextPallet() throws Exception {
        long[] j = confirmJobWithFullPallet("WD", "7241", true);
        assertThat(ok(receive("execution.started", "{\"executionId\":" + j[1] + "}"))).isTrue();
        measureOk(j[3]);
        assertThat(measure(j[2], "REJECT", "\"SIZE_MISMATCH\"")).hasStatus(201);
        assertThat(boxRepository.findById(j[3]).orElseThrow().getStatus()).isEqualTo(BoxStatus.BUFFERED); // not FAILED

        JsonNode next = swapAndStartNext(j[1], j[0], 2);
        assertThat(next.at("/data/palletCount").asInt()).isEqualTo(2);
        assertThat(next.at("/data/placements")).hasSize(2);
        long second = next.at("/data/executionId").asLong();
        JsonNode carried = lastStepAssign(second);
        assertThat(carried.at("/data/boxId").asLong()).isEqualTo(j[3]);
        assertThat(carried.at("/data/positionCm/x").asDouble()).isEqualTo(55.0);
        measureOk(j[4]);
        placeEverything(second, 2);
        assertThat(loadJobRepository.findById(j[0]).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);
    }

    @Test
    void boxThatFitsNoLaterPalletGetsANewOneBeforeTheNextJob() throws Exception {
        destinationRepository.save(new Destination("WE", "test WE", 6,
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long[] j = confirmJobWithFullPallet("WE", "7242", false);
        // the line's next job is already confirmed and has taken PLT-...-WE-03 and -04
        long queued = plannedJob("WE", "7243", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == queued);
        long queuedExecution = confirm(queued, preview.at("/data/cells/0/planId").asLong());

        assertThat(ok(receive("execution.started", "{\"executionId\":" + j[1] + "}"))).isTrue();
        measureOk(j[3]);
        assertThat(measure(j[2], "REJECT", "\"SIZE_MISMATCH\"")).hasStatus(201);
        JsonNode second = swapAndStartNext(j[1], j[0], 2);
        assertThat(second.at("/data/palletCount").asInt()).isEqualTo(3);
        long secondId = second.at("/data/executionId").asLong();
        measureOk(j[4]);
        placeEverything(secondId, 1);
        JsonNode swap = find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == secondId).orElseThrow();
        assertThat(swap.at("/data/nextPalletId").asString()).endsWith("-WE-05");
        assertThat(loadJobRepository.findById(j[0]).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.EXECUTING);

        // reconnect: the added pallet comes before the queued job
        long before = assignsOf(queuedExecution);
        receive("hello", "{\"clientId\":\"unreal-sim-01\",\"robots\":[]}");
        assertThat(assignsOf(queuedExecution)).isEqualTo(before);
        long third = swapAndStartNext(secondId, j[0], 3).at("/data/executionId").asLong();
        assertThat(lastStepAssign(third).at("/data/boxId").asLong()).isEqualTo(j[3]);
        placeEverything(third, 1);
        assertThat(loadJobRepository.findById(j[0]).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);

        // as-is stays the plan as it was made: two pallets
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/comparison", j[0]).exchange())
                .bodyJson().extractingPath("$.asIs.palletCount").isEqualTo(2);
    }

    private long assignsOf(long executionId) {
        return sent.stream().filter(m -> type(m, "execution.assign") && m.at("/data/executionId").asLong() == executionId)
                .count();
    }

    @Test
    void operatorExcludesThePlannedBoxOfAQrUnreadableReject() throws Exception {
        long jobId = plannedJob("W5", "7205", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        JsonNode placements = preview.at("/data/cells/0/placements");
        long b1 = placements.get(0).at("/boxId").asLong(), b2 = placements.get(1).at("/boxId").asLong(),
                b3 = placements.get(2).at("/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();
        measureOk(b1);
        measureOk(b2);
        placeEverything(executionId, 2);

        // box 3's QR could not be read: vision stored a reject without a tracking number, so the pallet waits for box 3
        MvcTestResult unreadable = mvc.post().uri("/api/v1/boxes/measurements").contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"REJECT\",\"measuredCm\":{\"w\":30,\"d\":20,\"h\":10},\"measuredAt\":\"2026-12-18T10:00:00+09:00\"}")
                .exchange();
        assertThat(unreadable).hasStatus(201);
        int rejectId = JsonPath.read(unreadable.getResponse().getContentAsString(), "$.boxId");
        assertThat(find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == executionId)).isEmpty();
        String rejectsBefore = metricsBoxes();

        assertThat(exclude(b1, rejectId)).hasStatus(409)
                .bodyJson().extractingPath("$.error.code").isEqualTo("BOX_NOT_EXPECTED");
        assertThat(exclude(b3, b2)).hasStatus(409)
                .bodyJson().extractingPath("$.error.code").isEqualTo("REJECT_NOT_MATCHABLE");
        MvcTestResult excluded = exclude(b3, rejectId);
        assertThat(excluded).hasStatusOk();
        assertThat(excluded).bodyJson().extractingPath("$.status").isEqualTo("REJECTED");
        assertThat(excluded).bodyJson().extractingPath("$.reason").isEqualTo("QR_UNREADABLE");
        assertThat(mvc.get().uri("/api/v1/boxes/{id}", rejectId).exchange())
                .bodyJson().extractingPath("$.matchedBoxId").isEqualTo((int) b3);
        assertThat(find(m -> type(m, "pallet.swap.request") && m.at("/data/executionId").asLong() == executionId)).isPresent();
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);
        assertThat(exclude(b3, rejectId)).hasStatus(409);
        // one physical box: the reject and the excluded box count once, so the totals do not move
        assertThat(metricsBoxes()).isEqualTo(rejectsBefore);
    }

    private MvcTestResult exclude(long boxId, long rejectBoxId) {
        return mvc.post().uri("/api/v1/boxes/{id}/exclude", boxId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rejectBoxId\":" + rejectBoxId + "}").exchange();
    }

    /** measured and rejected totals over all destinations */
    private String metricsBoxes() throws Exception {
        String body = mvc.get().uri("/api/v1/metrics").exchange().getResponse().getContentAsString();
        return JsonPath.read(body, "$.boxes.measured") + "/" + JsonPath.read(body, "$.boxes.rejected");
    }

    @Test
    void controlIsForwardedAndResetEndsUnfinishedWork() throws Exception {
        assertThat(mvc.get().uri("/api/v1/control").exchange()).bodyJson().extractingPath("$.unrealConnected").isEqualTo(true);
        assertThat(control("{\"action\":\"SET_SPEED\"}")).hasStatus(400);
        assertThat(control("{\"action\":\"SET_SPEED\",\"speed\":2}")).hasStatusOk()
                .bodyJson().extractingPath("$.speed").isEqualTo(2.0);
        assertThat(lastOf("control").at("/data/speed").asDouble()).isEqualTo(2.0);
        assertThat(control("{\"action\":\"PAUSE\"}")).hasStatusOk().bodyJson().extractingPath("$.paused").isEqualTo(true);
        assertThat(lastOf("control").at("/data/action").asString()).isEqualTo("PAUSE");
        assertThat(lastOf("control").at("/data/speed").isNull()).isTrue();

        // one box placed, then RESET: the job is cancelled, the pallet ends FAILED, the other boxes are free again
        Destination w6 = destination("W6");
        long jobId = plannedJob("W6", "7206", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        long first = preview.at("/data/cells/0/placements/0/boxId").asLong();
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();
        measureOk(first);
        placeEverything(executionId, 1);

        MvcTestResult reset = control("{\"action\":\"RESET\"}");
        assertThat(reset).hasStatusOk();
        assertThat(reset).bodyJson().extractingPath("$.paused").isEqualTo(false);
        assertThat(reset).bodyJson().extractingPath("$.speed").isEqualTo(1.0);
        assertThat(lastOf("control").at("/data/action").asString()).isEqualTo("RESET");
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.CANCELLED);
        assertThat(mvc.get().uri("/api/v1/executions/{id}", executionId).exchange())
                .bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(boxRepository.findById(first).orElseThrow().getStatus()).isEqualTo(BoxStatus.PLACED);
        assertThat(mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + w6.getId() + "}").exchange())
                .hasStatus(201).bodyJson().extractingPath("$.boxCount").isEqualTo(2);
    }

    private MvcTestResult control(String body) {
        return mvc.post().uri("/api/v1/control").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private JsonNode lastOf(String type) {
        List<JsonNode> found = sent.stream().filter(m -> type(m, type)).toList();
        assertThat(found).isNotEmpty();
        return found.get(found.size() - 1);
    }

    @Test
    void cancelSendsExecutionCancel() throws Exception {
        long jobId = plannedJob("W2", "7202", 3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        long executionId = confirm(jobId, preview.at("/data/cells/0/planId").asLong());

        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/cancel", jobId).exchange()).hasStatusOk();
        JsonNode cancel = find(m -> type(m, "execution.cancel") && m.at("/data/executionId").asLong() == executionId)
                .orElseThrow();
        assertThat(cancel.at("/data/reasonCode").asString()).isEqualTo("CANCELLED_BY_WEB");
        assertThat(errorCode(receive("execution.started", "{\"executionId\":" + executionId + "}")))
                .isEqualTo("EXECUTION_NOT_FOUND");
    }

    @Test
    void rejectedBoxIsSpawnedWithoutDestination() throws Exception {
        MvcTestResult rejected = mvc.post().uri("/api/v1/boxes/measurements").contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"REJECT\",\"measuredAt\":\"2026-12-17T10:00:00+09:00\"}").exchange();
        assertThat(rejected).hasStatus(201);
        long boxId = ((Number) JsonPath.read(rejected.getResponse().getContentAsString(), "$.boxId")).longValue();
        JsonNode spawn = find(m -> type(m, "box.spawn") && m.at("/data/boxId").asLong() == boxId).orElseThrow();
        assertThat(spawn.at("/data/status").asString()).isEqualTo("REJECTED");
        assertThat(spawn.at("/data/reason").asString()).isEqualTo("QR_UNREADABLE");
        assertThat(spawn.at("/data/destinationId").isNull()).isTrue();
        assertThat(spawn.at("/data/sizeCm").isNull()).isTrue();
        assertThat(spawn.at("/data/nominalCm").isNull()).isTrue();
    }

    /** QR 20x30, measured 34x20: the QR size is sent long side first too, so the two can be drawn over each other. */
    @Test
    void sizeMismatchIsSpawnedWithTheQrSizeAlongTheMeasuredOne() throws Exception {
        MvcTestResult rejected = mvc.post().uri("/api/v1/boxes/measurements").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"trackingNo":"728700000001","destinationCode":"A","nominalCm":{"w":20,"d":30,"h":10},
                         "measuredCm":{"w":34,"d":20,"h":11},"status":"REJECT","reason":"SIZE_MISMATCH",
                         "measuredAt":"2026-12-24T10:00:00+09:00"}""").exchange();
        assertThat(rejected).hasStatus(201);
        long boxId = ((Number) JsonPath.read(rejected.getResponse().getContentAsString(), "$.boxId")).longValue();
        JsonNode data = find(m -> type(m, "box.spawn") && m.at("/data/boxId").asLong() == boxId).orElseThrow().at("/data");
        assertThat(data.at("/sizeCm/x").asDouble()).isEqualTo(34);
        assertThat(data.at("/nominalCm/x").asDouble()).isEqualTo(30);
        assertThat(data.at("/nominalCm/y").asDouble()).isEqualTo(20);
        assertThat(data.at("/nominalCm/z").asDouble()).isEqualTo(10);
    }

    /** Sends one Unreal message and returns the ack for it. */
    private JsonNode receive(String type, String data) throws Exception {
        String msgId = "ue-test-" + (++ueSeq);
        handler.handleMessage(session, new TextMessage("{\"type\":\"" + type + "\",\"msgId\":\"" + msgId
                + "\",\"sentAt\":\"2026-12-17T10:00:00+09:00\",\"data\":" + data + "}"));
        return find(m -> type(m, "ack") && m.at("/data/replyTo").asString().equals(msgId)).orElseThrow();
    }

    private static String step(long executionId, int seq, long boxId, String result, String extra) {
        return "{\"executionId\":" + executionId + ",\"seq\":" + seq + ",\"boxId\":" + boxId + ",\"result\":\""
                + result + "\"" + (extra == null ? "" : "," + extra) + "}";
    }

    private static boolean type(JsonNode m, String type) {
        return m.at("/type").asString().equals(type);
    }

    private static boolean ok(JsonNode ack) {
        return ack.at("/data/ok").asBoolean();
    }

    private static String errorCode(JsonNode ack) {
        return ack.at("/data/error/code").asString();
    }

    private Optional<JsonNode> find(Predicate<JsonNode> p) {
        return sent.stream().filter(p).findFirst();
    }

    private JsonNode await(Predicate<JsonNode> p) throws InterruptedException {
        for (int i = 0; i < 50 && find(p).isEmpty(); i++) {
            Thread.sleep(100);
        }
        return find(p).orElseThrow();
    }

    private Destination destination(String code) {
        return destinationRepository.findByCode(code).orElseGet(() -> destinationRepository.save(
                new Destination(code, "test " + code, 3, destinationRepository.findByCode("A").orElseThrow()
                        .getPalletType())));
    }

    private long plannedJob(String code, String prefix, int count) throws Exception {
        return PlanFlowTest.plannedJob(mvc, loadJobRepository, destination(code).getId(), code, prefix, count);
    }

    private long confirm(long jobId, long planId) throws Exception {
        MvcTestResult confirmed = mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"planId\":" + planId + "}").exchange();
        assertThat(confirmed).hasStatusOk();
        return ((Number) JsonPath.read(confirmed.getResponse().getContentAsString(), "$.executionId")).longValue();
    }

    /** Vision sends a measurement for a registered box, with its QR info. */
    private MvcTestResult measure(long boxId, String status, String reason) throws Exception {
        return measure(boxId, status, reason, "{\"w\":30.2,\"d\":20,\"h\":10}");
    }

    private MvcTestResult measure(long boxId, String status, String reason, String measuredCm) throws Exception {
        String view = mvc.get().uri("/api/v1/boxes/{id}", boxId).exchange().getResponse().getContentAsString();
        String trackingNo = JsonPath.read(view, "$.trackingNo");
        String code = JsonPath.read(view, "$.destinationCode");
        return mvc.post().uri("/api/v1/boxes/measurements").contentType(MediaType.APPLICATION_JSON).content("""
                {"trackingNo":"%s","destinationCode":"%s","nominalCm":{"w":30,"d":20,"h":10},
                 "measuredCm":%s,"status":"%s","reason":%s,"measuredAt":"2026-12-18T10:00:00+09:00"}"""
                .formatted(trackingNo, code, measuredCm, status, reason)).exchange();
    }

    private void measureOk(long boxId) throws Exception {
        assertThat(measure(boxId, "OK", "null")).hasStatus(201);
    }

    /** Reports PLACED for each step.assign until the pallet has {@code count} placed boxes. */
    private void placeEverything(long executionId, int count) throws Exception {
        for (int i = 1; i <= count; i++) {
            List<JsonNode> assigns = stepAssigns(executionId);
            assertThat(assigns).hasSize(i);
            JsonNode a = assigns.get(i - 1);
            assertThat(ok(receive("step.result", step(executionId, a.at("/data/seq").asInt(),
                    a.at("/data/boxId").asLong(), "PLACED", null)))).isTrue();
        }
    }

    private List<JsonNode> stepAssigns(long executionId) {
        return sent.stream().filter(m -> type(m, "step.assign") && m.at("/data/executionId").asLong() == executionId)
                .toList();
    }

    private JsonNode lastStepAssign(long executionId) {
        List<JsonNode> assigns = stepAssigns(executionId);
        assertThat(assigns).isNotEmpty();
        return assigns.get(assigns.size() - 1);
    }
}
