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

/** Virtual boxes -> buffer full -> load job -> algorithm server (mocked) -> plans A/B/C. */
@SpringBootTest
@AutoConfigureMockMvc
public class PlanFlowTest {

    @Autowired MockMvcTester mvc;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired DestinationRepository destinationRepository;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void fullBufferCreatesLoadJobAndThreePlans() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> fakeResponse(inv.getArgument(0)));

        MvcTestResult created = mvc.post().uri("/api/v1/dev/virtual-boxes")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationCode\":\"A\",\"count\":12,\"seed\":7}")
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created).bodyJson().extractingPath("$.loadJobIds.length()").isEqualTo(1);
        assertThat(created).bodyJson().extractingPath("$.bufferCount").isEqualTo(2);
        assertThat(created).bodyJson().extractingPath("$.boxes.length()").isEqualTo(12);
        long loadJobId = ((Number) com.jayway.jsonpath.JsonPath.read(
                created.getResponse().getContentAsString(), "$.loadJobIds[0]")).longValue();

        awaitStatus(loadJobId, LoadJobStatus.PLANNED);

        MvcTestResult plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", loadJobId).exchange();
        assertThat(plans).hasStatusOk();
        assertThat(plans).bodyJson().extractingPath("$.items[*].strategy").asArray().containsExactly("A", "B", "C");
        assertThat(plans).bodyJson().extractingPath("$.items[0].placedCount").isEqualTo(10);
        long planId = ((Number) com.jayway.jsonpath.JsonPath.read(
                plans.getResponse().getContentAsString(), "$.items[0].planId")).longValue();

        MvcTestResult detail = mvc.get().uri("/api/v1/plans/{id}", planId).exchange();
        assertThat(detail).hasStatusOk();
        assertThat(detail).bodyJson().extractingPath("$.placements.length()").isEqualTo(10);
        assertThat(detail).bodyJson().extractingPath("$.placements[0].seq").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.placements[0].positionCm.x").isEqualTo(5.0);

        MvcTestResult job = mvc.get().uri("/api/v1/load-jobs/{id}", loadJobId).exchange();
        assertThat(job).hasStatusOk();
        assertThat(job).bodyJson().extractingPath("$.createdBy").isEqualTo("AUTO");
        assertThat(job).bodyJson().extractingPath("$.boxes.length()").isEqualTo(10);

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

        mvc.post().uri("/api/v1/dev/virtual-boxes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationCode\":\"B\",\"count\":3,\"seed\":1}").exchange();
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
                .bodyJson().extractingPath("$.error.code").isEqualTo("BUFFER_EMPTY");
        assertThat(mvc.post().uri("/api/v1/dev/virtual-boxes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationCode\":\"A\",\"count\":0}").exchange())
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

    /** One plan per requested mode; boxes in a 10cm grid, each at its own corner. */
    public static AlgorithmDtos.PlanResponse fakeResponse(PlanRequest request) {
        List<AlgorithmDtos.Plan> plans = new ArrayList<>();
        for (String mode : request.modes()) {
            List<AlgorithmDtos.Placement> placements = new ArrayList<>();
            int order = 1;
            for (AlgorithmDtos.BoxIn box : request.boxes()) {
                int i = order - 1;
                placements.add(new AlgorithmDtos.Placement(order++, box.boxId(),
                        (i % 5) * 10, (i / 5) * 10, 0, 10, 10, 10, 0));
            }
            plans.add(new AlgorithmDtos.Plan(mode, placements, List.of(),
                    new AlgorithmDtos.Metrics(0.5, 10.0, 1.0, 0.1, 85), false));
        }
        return new AlgorithmDtos.PlanResponse(request.loadJobId(), plans);
    }
}
