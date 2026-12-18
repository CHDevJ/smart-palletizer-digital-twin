package com.example.demo.unreal;

import com.example.demo.algorithm.AlgorithmClient;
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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Drives /ws/unreal with a fake Unreal session: spawn, preview, assign, steps, completion, cancel. Destinations W1, W2. */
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
    void fullExecution() throws Exception {
        Destination w1 = destination("W1");
        long jobId = plannedJob("W1");

        assertThat(sent.stream().filter(m -> type(m, "box.spawn")
                && m.at("/data/destinationCode").asString().equals("W1"))).hasSize(3);
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        assertThat(preview.at("/data/cells")).hasSize(3);
        assertThat(preview.at("/data/cells/0/cell").asString()).isEqualTo("CellA");
        assertThat(preview.at("/msgId").asString()).startsWith("be-");

        JsonNode helloAck = receive("hello", "{\"clientId\":\"unreal-sim-01\",\"robots\":[{\"robotId\":\"robot-w1\",\"destinationId\":"
                + w1.getId() + "}]}");
        assertThat(helloAck.at("/data/ok").asBoolean()).isTrue();

        long planId = preview.at("/data/cells/1/planId").asLong();
        MvcTestResult confirmed = mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"planId\":" + planId + "}").exchange();
        assertThat(confirmed).hasStatusOk();
        long executionId = ((Number) JsonPath.read(confirmed.getResponse().getContentAsString(), "$.executionId")).longValue();
        assertThat(find(m -> type(m, "plan.preview.clear") && m.at("/data/loadJobId").asLong() == jobId)).isPresent();
        JsonNode assign = find(m -> type(m, "execution.assign") && m.at("/data/executionId").asLong() == executionId)
                .orElseThrow();
        assertThat(assign.at("/data/robotId").asString()).isEqualTo("robot-w1");
        assertThat(assign.at("/data/strategy").asString()).isEqualTo("B");
        assertThat(assign.at("/data/placements")).hasSize(3);
        assertThat(assign.at("/data/pallet/lengthCm").isNumber()).isTrue();
        String palletId = assign.at("/data/palletId").asString();
        assertThat(palletId).isEqualTo("PLT-%s-%04d".formatted(
                LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE), executionId));

        // reconnect: hello sends the unfinished assign again
        sent.clear();
        receive("hello", "{\"clientId\":\"unreal-sim-01\",\"robots\":[]}");
        assertThat(find(m -> type(m, "execution.assign") && m.at("/data/executionId").asLong() == executionId)).isPresent();

        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId
                + ",\"robotId\":\"robot-w1\",\"palletId\":\"PLT-1\"}"))).isTrue();
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.EXECUTING);
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/cancel", jobId).exchange()).hasStatus(409);

        JsonNode first = assign.at("/data/placements/0");
        double x = first.at("/positionCm/x").asDouble() + 0.3;
        double y = first.at("/positionCm/y").asDouble() + 0.4;
        JsonNode stepAck = receive("step.result", step(executionId, 1, first.at("/boxId").asLong(), "PLACED",
                "\"actualPositionCm\":{\"x\":" + x + ",\"y\":" + y + ",\"z\":" + first.at("/positionCm/z").asDouble() + "}"));
        assertThat(ok(stepAck)).isTrue();
        assertThat(stepAck.at("/data/progress/done").asInt()).isEqualTo(1);
        assertThat(stepAck.at("/data/progress/total").asInt()).isEqualTo(3);

        assertThat(errorCode(receive("step.result", step(executionId, 1, first.at("/boxId").asLong(), "PLACED", null))))
                .isEqualTo("STEP_ALREADY_REPORTED");
        assertThat(errorCode(receive("step.result", step(executionId, 2, 999999, "PLACED", null))))
                .isEqualTo("BOX_MISMATCH");
        assertThat(ok(receive("step.result", step(executionId, 2, assign.at("/data/placements/1/boxId").asLong(),
                "FAILED", "\"errorCode\":\"GRIP_FAILED\"")))).isTrue();
        assertThat(ok(receive("step.result", step(executionId, 3, assign.at("/data/placements/2/boxId").asLong(),
                "SKIPPED", null)))).isTrue();

        JsonNode done = receive("execution.completed", "{\"executionId\":" + executionId
                + ",\"result\":\"COMPLETED\",\"finalStackHeightCm\":30.0}");
        assertThat(ok(done)).isTrue();
        assertThat(done.at("/data/progress/failed").asInt()).isEqualTo(2);
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.COMPLETED);
        assertThat(boxRepository.countByDestinationIdAndStatus(w1.getId(), BoxStatus.PLACED)).isEqualTo(1);
        assertThat(boxRepository.countByDestinationIdAndStatus(w1.getId(), BoxStatus.FAILED)).isEqualTo(2);

        MvcTestResult detail = mvc.get().uri("/api/v1/executions/{id}", executionId).exchange();
        assertThat(detail).hasStatusOk();
        assertThat(detail).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(detail).bodyJson().extractingPath("$.palletId").isEqualTo(palletId); // not Unreal's "PLT-1"
        assertThat(detail).bodyJson().extractingPath("$.steps[0].positionErrorCm").isEqualTo(0.5);
        assertThat(detail).bodyJson().extractingPath("$.steps[1].errorCode").isEqualTo("GRIP_FAILED");

        assertThat(errorCode(receive("execution.started", "{\"executionId\":999999}"))).isEqualTo("EXECUTION_NOT_FOUND");
        assertThat(errorCode(receive("pallet.explode", "{}"))).isEqualTo("UNKNOWN_TYPE");
        assertThat(errorCode(receive("step.result", null))).isEqualTo("BAD_MESSAGE");
        handler.handleMessage(session, new TextMessage("not json"));
        assertThat(sent.get(sent.size() - 1).at("/data/error/code").asString()).isEqualTo("BAD_MESSAGE");
    }

    @Test
    void cancelSendsExecutionCancel() throws Exception {
        long jobId = plannedJob("W2");
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        MvcTestResult confirmed = mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":" + preview.at("/data/cells/0/planId").asLong() + "}").exchange();
        long executionId = ((Number) JsonPath.read(confirmed.getResponse().getContentAsString(), "$.executionId")).longValue();

        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/cancel", jobId).exchange()).hasStatusOk();
        JsonNode cancel = find(m -> type(m, "execution.cancel") && m.at("/data/executionId").asLong() == executionId)
                .orElseThrow();
        assertThat(cancel.at("/data/reasonCode").asString()).isEqualTo("CANCELLED_BY_WEB");
        assertThat(errorCode(receive("execution.started", "{\"executionId\":" + executionId + "}")))
                .isEqualTo("EXECUTION_NOT_FOUND");
    }

    @Test
    void failedMidwayMarksUnreportedBoxesFailed() throws Exception {
        Destination w3 = destination("W3");
        long jobId = plannedJob("W3");
        JsonNode preview = await(m -> type(m, "plan.preview") && m.at("/data/loadJobId").asLong() == jobId);
        MvcTestResult confirmed = mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":" + preview.at("/data/cells/2/planId").asLong() + "}").exchange();
        long executionId = ((Number) JsonPath.read(confirmed.getResponse().getContentAsString(), "$.executionId")).longValue();
        JsonNode first = preview.at("/data/cells/2/placements/0");

        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue();
        assertThat(ok(receive("execution.started", "{\"executionId\":" + executionId + "}"))).isTrue(); // re-sent
        assertThat(ok(receive("step.result", step(executionId, 1, first.at("/boxId").asLong(), "PLACED", null)))).isTrue();
        assertThat(ok(receive("execution.completed", "{\"executionId\":" + executionId + ",\"result\":\"FAILED\"}"))).isTrue();

        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.FAILED);
        assertThat(boxRepository.countByDestinationIdAndStatus(w3.getId(), BoxStatus.PLACED)).isEqualTo(1);
        assertThat(boxRepository.countByDestinationIdAndStatus(w3.getId(), BoxStatus.FAILED)).isEqualTo(2);
        assertThat(boxRepository.countByDestinationIdAndStatus(w3.getId(), BoxStatus.ASSIGNED)).isZero();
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

    private long plannedJob(String code) throws Exception {
        destination(code);
        MvcTestResult created = mvc.post().uri("/api/v1/dev/virtual-boxes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationCode\":\"" + code + "\",\"count\":3,\"seed\":3}").exchange();
        long jobId = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.loadJobIds[0]")).longValue();
        for (int i = 0; i < 50 && loadJobRepository.findById(jobId).orElseThrow().getStatus() != LoadJobStatus.PLANNED; i++) {
            Thread.sleep(100);
        }
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.PLANNED);
        return jobId;
    }
}
