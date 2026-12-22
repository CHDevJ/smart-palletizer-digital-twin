package com.example.demo.plan;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmDtos;
import com.example.demo.algorithm.AlgorithmDtos.PlanRequest;
import com.example.demo.algorithm.AlgorithmException;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.LoadJobRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** QR info -> simulation (load job) -> algorithm server (mocked), one call per pallet -> plans A/B/C. */
@SpringBootTest
@AutoConfigureMockMvc
public class PlanFlowTest {

    @Autowired MockMvcTester mvc;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired DestinationRepository destinationRepository;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void simulationPlansEveryRegisteredBoxOnAsManyPalletsAsNeeded() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> fakeResponse(inv.getArgument(0)));
        assertThat(registerShipments(mvc, "A", "7001", 12)).hasStatus(HttpStatus.CREATED);

        MvcTestResult created = mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + destinationId("A") + "}").exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created).bodyJson().extractingPath("$.boxCount").isEqualTo(12);
        long loadJobId = ((Number) com.jayway.jsonpath.JsonPath.read(
                created.getResponse().getContentAsString(), "$.loadJobId")).longValue();

        awaitStatus(loadJobId, LoadJobStatus.PLANNED);

        MvcTestResult plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", loadJobId).exchange();
        assertThat(plans).hasStatusOk();
        assertThat(plans).bodyJson().extractingPath("$.items[*].strategy").asArray().containsExactly("A", "B", "C");
        assertThat(plans).bodyJson().extractingPath("$.items[0].placedCount").isEqualTo(12);
        assertThat(plans).bodyJson().extractingPath("$.items[0].palletCount").isEqualTo(2); // 10 per pallet
        long planId = ((Number) com.jayway.jsonpath.JsonPath.read(
                plans.getResponse().getContentAsString(), "$.items[0].planId")).longValue();

        MvcTestResult detail = mvc.get().uri("/api/v1/plans/{id}", planId).exchange();
        assertThat(detail).hasStatusOk();
        assertThat(detail).bodyJson().extractingPath("$.placements.length()").isEqualTo(12);
        assertThat(detail).bodyJson().extractingPath("$.placements[0].seq").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.placements[0].positionCm.x").isEqualTo(15.0);
        assertThat(detail).bodyJson().extractingPath("$.placements[10].seq").isEqualTo(11);
        assertThat(detail).bodyJson().extractingPath("$.placements[10].palletSeq").isEqualTo(2);

        // every registered box of A is taken, so a second simulation has nothing to plan
        assertThat(mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + destinationId("A") + "}").exchange())
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.error.code").isEqualTo("NO_BOXES");

        // re-request drops old plans and plans again
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/plans", loadJobId).exchange())
                .hasStatus(HttpStatus.ACCEPTED);
        awaitStatus(loadJobId, LoadJobStatus.PLANNED);
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/plans", loadJobId).exchange())
                .bodyJson().extractingPath("$.items.length()").isEqualTo(3);
    }

    @Test
    void algorithmErrorMarksPlanFailed() throws Exception {
        when(algorithmClient.plan(any())).thenThrow(new AlgorithmException("MODEL_NOT_READY", "loading"));

        registerShipments(mvc, "B", "7002", 3);
        MvcTestResult manual = mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + destinationId("B") + "}").exchange();
        assertThat(manual).hasStatus(HttpStatus.CREATED);
        assertThat(manual).bodyJson().extractingPath("$.createdBy").isEqualTo("MANUAL");
        assertThat(manual).bodyJson().extractingPath("$.boxCount").isEqualTo(3);
        long loadJobId = ((Number) com.jayway.jsonpath.JsonPath.read(
                manual.getResponse().getContentAsString(), "$.loadJobId")).longValue();

        awaitStatus(loadJobId, LoadJobStatus.PLAN_FAILED);
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/plans", loadJobId).exchange())
                .bodyJson().extractingPath("$.planErrorCode").isEqualTo("MODEL_NOT_READY");
    }

    @Test
    void loadJobPlansOnlyTheBoxesOfOneUpload() throws Exception {
        when(algorithmClient.plan(any())).thenThrow(new AlgorithmException("MODEL_NOT_READY", "loading"));
        registerShipments(mvc, "B", "7003", 2); // an earlier upload still waiting on the same destination
        MvcTestResult upload = registerShipments(mvc, "B", "7004", 3);
        assertThat(upload).bodyJson().extractingPath("$.boxes.length()").isEqualTo(3);
        assertThat(upload).bodyJson().extractingPath("$.boxes[0].trackingNo").isEqualTo("700400000001");
        assertThat(upload).bodyJson().extractingPath("$.boxes[0].destinationCode").isEqualTo("B");
        List<Integer> boxIds = com.jayway.jsonpath.JsonPath.read(upload.getResponse().getContentAsString(),
                "$.boxes[*].boxId");

        MvcTestResult job = mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + destinationId("B") + ",\"boxIds\":" + boxIds + "}").exchange();
        assertThat(job).hasStatus(HttpStatus.CREATED);
        assertThat(job).bodyJson().extractingPath("$.boxCount").isEqualTo(3);
    }

    @Test
    void errorsUseErrorResponseFormat() {
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}", 999999).exchange())
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("LOAD_JOB_NOT_FOUND");
        assertThat(mvc.get().uri("/api/v1/plans/{id}", 999999).exchange())
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PLAN_NOT_FOUND");
        assertThat(mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + destinationId("D") + "}").exchange())
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.error.code").isEqualTo("NO_BOXES");
        assertThat(mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{}").exchange())
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.error.code").isEqualTo("VALIDATION_ERROR");
    }

    private long destinationId(String code) {
        return destinationRepository.findByCode(code).orElseThrow().getId();
    }

    private void awaitStatus(long loadJobId, LoadJobStatus expected) throws InterruptedException {
        LoadJobStatus status = null;
        for (int i = 0; i < 50; i++) {
            status = loadJobRepository.findById(loadJobId).orElseThrow().getStatus();
            if (status == expected) return;
            Thread.sleep(100);
        }
        assertThat(status).isEqualTo(expected);
    }

    /** Registers shipments for a destination, runs a simulation and waits until its plans are ready. */
    public static long plannedJob(MockMvcTester mvc, LoadJobRepository loadJobRepository, long destinationId,
                                  String destinationCode, String prefix, int count) throws Exception {
        assertThat(registerShipments(mvc, destinationCode, prefix, count)).hasStatus(HttpStatus.CREATED);
        MvcTestResult created = mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + destinationId + "}").exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        long jobId = ((Number) com.jayway.jsonpath.JsonPath.read(
                created.getResponse().getContentAsString(), "$.loadJobId")).longValue();
        for (int i = 0; i < 50 && loadJobRepository.findById(jobId).orElseThrow().getStatus() != LoadJobStatus.PLANNED; i++) {
            Thread.sleep(100);
        }
        assertThat(loadJobRepository.findById(jobId).orElseThrow().getStatus()).isEqualTo(LoadJobStatus.PLANNED);
        return jobId;
    }

    /** Registers {@code count} shipments of 30x20x10cm for a destination; tracking numbers start with prefix. */
    public static MvcTestResult registerShipments(MockMvcTester mvc, String destinationCode, String prefix, int count) {
        StringBuilder items = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            items.append(i == 1 ? "" : ",").append("""
                    {"trackingNo":"%s%08d","destinationCode":"%s","nominalCm":{"w":30,"d":20,"h":10}}"""
                    .formatted(prefix, i, destinationCode));
        }
        return mvc.post().uri("/api/v1/shipments").contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[" + items + "]}").exchange();
    }

    /** One plan per requested mode; at most 10 boxes per pallet on a 10cm grid with their own size, the rest unplaced. */
    public static AlgorithmDtos.PlanResponse fakeResponse(PlanRequest request) {
        List<AlgorithmDtos.Plan> plans = new ArrayList<>();
        for (String mode : request.modes()) {
            List<AlgorithmDtos.Placement> placements = new ArrayList<>();
            List<Long> unplaced = new ArrayList<>();
            int order = 1;
            for (AlgorithmDtos.BoxIn box : request.boxes()) {
                if (order > 10) {
                    unplaced.add(box.boxId());
                    continue;
                }
                int i = order - 1;
                placements.add(new AlgorithmDtos.Placement(order++, box.boxId(),
                        (i % 5) * 10, (i / 5) * 10, 0, box.w().doubleValue(), box.l().doubleValue(), box.h().doubleValue(), 0));
            }
            plans.add(new AlgorithmDtos.Plan(mode, placements, unplaced,
                    new AlgorithmDtos.Metrics(0.5, 10.0, 1.0, 0.1, 85), !unplaced.isEmpty()));
        }
        return new AlgorithmDtos.PlanResponse(request.loadJobId(), plans);
    }
}
