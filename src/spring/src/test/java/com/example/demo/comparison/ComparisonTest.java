package com.example.demo.comparison;

import org.springframework.transaction.support.TransactionTemplate;
import com.example.demo.domain.LoadJobStatus;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmDtos;
import com.example.demo.domain.Destination;
import com.example.demo.plan.PlanFlowTest;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.LoadJobRepository;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * Declared 30x20x10 for three boxes, planned in a row at x = 0, 31, 80. Measured: 30 (fine), 33 (hits its neighbor),
 * 30.4 (sticks out of the 110cm pallet). Re-planned from the measured sizes, all three fit.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ComparisonTest {

    @Autowired MockMvcTester mvc;
    @Autowired DestinationRepository destinationRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired TransactionTemplate tx;
    @Autowired HikariDataSource dataSource;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void declaredSizePlanMeetsMeasuredBoxes() throws Exception {
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            boolean measured = r.boxes().stream().anyMatch(b -> b.w().doubleValue() > 30);
            List<AlgorithmDtos.Placement> placements = new ArrayList<>();
            double x = 0;
            for (int i = 0; i < r.boxes().size(); i++) {
                AlgorithmDtos.BoxIn b = r.boxes().get(i);
                double at = measured ? x : new double[]{0, 31, 80}[i];
                placements.add(new AlgorithmDtos.Placement(i + 1, b.boxId(), at, 0, 0,
                        b.w().doubleValue(), b.l().doubleValue(), b.h().doubleValue(), 0));
                x += b.w().doubleValue() + 1;
            }
            List<AlgorithmDtos.Plan> plans = r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode, placements,
                    List.of(), new AlgorithmDtos.Metrics(measured ? 0.4 : 0.35, 10.0, 1.0, 0.1, 80), false)).toList();
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), plans);
        }).when(algorithmClient).plan(any());
        Destination c1 = destinationRepository.save(new Destination("C1", "test C1", 10,
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long jobId = PlanFlowTest.plannedJob(mvc, loadJobRepository, c1.getId(), "C1", "7501", 3);

        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/comparison", jobId).exchange()).hasStatus(409)
                .bodyJson().extractingPath("$.error.code").isEqualTo("COMPARISON_NOT_READY"); // not confirmed
        String plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", jobId).exchange().getResponse().getContentAsString();
        long planId = ((Number) JsonPath.read(plans, "$.items[0].planId")).longValue();
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":" + planId + "}").exchange()).hasStatusOk();

        measure("750100000001", 30);
        measure("750100000002", 33);
        measure("750100000003", 30.4);

        MvcTestResult comparison = mvc.get().uri("/api/v1/load-jobs/{id}/comparison", jobId).exchange();
        assertThat(comparison).hasStatusOk();
        assertThat(comparison).bodyJson().extractingPath("$.boxes").isEqualTo(3);
        assertThat(comparison).bodyJson().extractingPath("$.asIs.overlapping").isEqualTo(2);
        assertThat(comparison).bodyJson().extractingPath("$.asIs.outOfPallet").isEqualTo(1);
        assertThat(comparison).bodyJson().extractingPath("$.asIs.overHeight").isEqualTo(0);
        assertThat(comparison).bodyJson().extractingPath("$.asIs.problemBoxes").isEqualTo(3);
        assertThat(comparison).bodyJson().extractingPath("$.asIs.fillRatePct").isEqualTo(35.0);
        assertThat(comparison).bodyJson().extractingPath("$.toBe.placedCount").isEqualTo(3);
        assertThat(comparison).bodyJson().extractingPath("$.toBe.unplacedCount").isEqualTo(0);
        assertThat(comparison).bodyJson().extractingPath("$.toBe.palletCount").isEqualTo(1);
        assertThat(comparison).bodyJson().extractingPath("$.toBe.fillRatePct").isEqualTo(40.0);

        // completed: computed once, then answered from memory
        tx.executeWithoutResult(s -> loadJobRepository.findById(jobId).orElseThrow().changeStatus(LoadJobStatus.COMPLETED));
        clearInvocations(algorithmClient);
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/comparison", jobId).exchange()).hasStatusOk();
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/comparison", jobId).exchange()).hasStatusOk()
                .bodyJson().extractingPath("$.toBe.fillRatePct").isEqualTo(40.0);
        verify(algorithmClient, times(1)).plan(any());
    }

    /** The result screen opens while the comparison is still being computed (DT-78). */
    @Test
    void requestsDuringTheComputationShareItAndHoldNoDbConnection() throws Exception {
        CountDownLatch computing = new CountDownLatch(1), finish = new CountDownLatch(1);
        AtomicInteger comparisonCalls = new AtomicInteger();
        doAnswer(inv -> {
            AlgorithmDtos.PlanRequest r = inv.getArgument(0);
            if (r.modes().size() == 1) { // the comparison plans one mode, a simulation all three
                comparisonCalls.incrementAndGet();
                computing.countDown();
                assertThat(finish.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return new AlgorithmDtos.PlanResponse(r.loadJobId(), r.modes().stream().map(mode -> new AlgorithmDtos.Plan(mode,
                    List.of(new AlgorithmDtos.Placement(1, r.boxes().get(0).boxId(), 0, 0, 0, 30, 20, 10, 0)),
                    List.of(), new AlgorithmDtos.Metrics(0.4, 10.0, 1.0, 0.1, 80), false)).toList());
        }).when(algorithmClient).plan(any());
        Destination c1 = destinationRepository.save(new Destination("C2", "test C2", 10,
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long jobId = PlanFlowTest.plannedJob(mvc, loadJobRepository, c1.getId(), "C2", "7502", 1);
        String plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", jobId).exchange().getResponse().getContentAsString();
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":" + JsonPath.read(plans, "$.items[0].planId") + "}").exchange()).hasStatusOk();
        measure("C2", "750200000001", 30);
        tx.executeWithoutResult(s -> loadJobRepository.findById(jobId).orElseThrow().changeStatus(LoadJobStatus.COMPLETED));

        List<CompletableFuture<MvcTestResult>> requests = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            requests.add(CompletableFuture.supplyAsync(
                    () -> mvc.get().uri("/api/v1/load-jobs/{id}/comparison", jobId).exchange()));
        }
        int held;
        try {
            assertThat(computing.await(10, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(500); // the other two are waiting by now
            held = dataSource.getHikariPoolMXBean().getActiveConnections();
        } finally {
            finish.countDown();
        }
        for (CompletableFuture<MvcTestResult> r : requests) {
            assertThat(r.get(20, TimeUnit.SECONDS)).hasStatusOk().bodyJson().extractingPath("$.toBe.fillRatePct").isEqualTo(40.0);
        }
        assertThat(comparisonCalls.get()).isEqualTo(1);
        assertThat(held).isZero();
    }

    private void measure(String trackingNo, double w) {
        measure("C1", trackingNo, w);
    }

    private void measure(String destinationCode, String trackingNo, double w) {
        assertThat(mvc.post().uri("/api/v1/boxes/measurements").contentType(MediaType.APPLICATION_JSON).content("""
                {"trackingNo":"%s","destinationCode":"%s","nominalCm":{"w":30,"d":20,"h":10},
                 "measuredCm":{"w":%s,"d":20,"h":10},"status":"OK","measuredAt":"2026-12-18T10:00:00+09:00"}"""
                .formatted(trackingNo, destinationCode, w)).exchange()).hasStatus(201);
    }
}
