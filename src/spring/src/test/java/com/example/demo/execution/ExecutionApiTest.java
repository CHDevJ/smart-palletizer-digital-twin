package com.example.demo.execution;

import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.SizeCm;
import com.example.demo.domain.StepResult;
import com.example.demo.domain.Strategy;
import com.example.demo.domain.Vec3Cm;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.repository.PlanRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
class ExecutionApiTest {

    @Autowired MockMvcTester mvc;
    @Autowired TransactionTemplate tx;
    @Autowired DestinationRepository destinationRepository;
    @Autowired BoxRepository boxRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired PlanRepository planRepository;
    @Autowired ExecutionRepository executionRepository;

    @Test
    void listAndDetail() {
        long destinationId = tx.execute(s -> destinationRepository.save(new Destination("X1", "실행 테스트", 10,
                destinationRepository.findByCode("A").orElseThrow().getPalletType())).getId());
        long running = tx.execute(s -> createExecution(destinationId, 3, true));
        long ready = tx.execute(s -> createExecution(destinationId, 2, false));

        MvcTestResult list = mvc.get().uri("/api/v1/executions?destinationId={id}", destinationId).exchange();
        assertThat(list).hasStatusOk();
        assertThat(list).bodyJson().extractingPath("$.total").isEqualTo(2);
        assertThat(list).bodyJson().extractingPath("$.items[0].executionId").isEqualTo((int) ready);
        assertThat(mvc.get().uri("/api/v1/executions?destinationId={id}&status=RUNNING", destinationId).exchange())
                .bodyJson().extractingPath("$.items[*].executionId").asArray().containsExactly((int) running);

        MvcTestResult detail = mvc.get().uri("/api/v1/executions/{id}", running).exchange();
        assertThat(detail).hasStatusOk();
        assertThat(detail).bodyJson().extractingPath("$.status").isEqualTo("RUNNING");
        assertThat(detail).bodyJson().extractingPath("$.robotId").isEqualTo("robot-01");
        assertThat(detail).bodyJson().extractingPath("$.progress.done").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.progress.failed").isEqualTo(1);
        assertThat(detail).bodyJson().extractingPath("$.progress.total").isEqualTo(3);
        assertThat(detail).bodyJson().extractingPath("$.placements.length()").isEqualTo(3);
        assertThat(detail).bodyJson().extractingPath("$.steps[0].actualPositionCm.x").isEqualTo(5.1);
        assertThat(detail).bodyJson().extractingPath("$.steps[1].errorCode").isEqualTo("GRIP_FAILED");

        assertThat(mvc.get().uri("/api/v1/executions/{id}", 999999).exchange()).hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("EXECUTION_NOT_FOUND");
        assertThat(mvc.get().uri("/api/v1/executions?status=NOPE").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
    }

    /** Planned on one pallet; one box rests on half of its base, one was rejected, one went to a second pallet. */
    @Test
    void resultShowsPlannedAndLoadedFigures() {
        long jobId = tx.execute(s -> {
            Destination destination = destinationRepository.save(new Destination("X2", "결과 테스트", 10,
                    destinationRepository.findByCode("A").orElseThrow().getPalletType()));
            LoadJob job = loadJobRepository.save(new LoadJob(destination, LoadJobCreatedBy.MANUAL));
            Plan plan = Plan.builder().loadJob(job).strategy(Strategy.A).placedCount(4).unplacedBoxIds(List.of())
                    .fillRatePct(bd("50.00")).stabilityScore(80).stackHeightCm(bd("30.0")).palletCount(1).build();
            Vec3Cm[] spots = {vec("55.0", "55.0", "0.0"), vec("65.0", "55.0", "10.0"), vec("20.0", "20.0", "0.0"),
                    vec("55.0", "55.0", "0.0")};
            for (int i = 0; i < 4; i++) {
                Box box = boxRepository.save(new Box(null, destination, MeasurementStatus.OK, null,
                        new SizeCm(bd("20.0"), bd("20.0"), bd("10.0")), new SizeCm(bd("20.0"), bd("20.0"), bd("10.0")),
                        OffsetDateTime.now()));
                box.assignTo(job);
                plan.addPlacement(new Placement(i + 1, 1, box, vec("20.0", "20.0", "10.0"), spots[i], 0, 1));
            }
            planRepository.save(plan);
            job.confirm(plan);
            plan.getPlacements().get(3).carryTo(plan.addPallet());
            for (int pallet = 1; pallet <= 2; pallet++) {
                Execution e = new Execution(job, plan, pallet, java.time.LocalDate.now(), 0);
                e.start("robot-01");
                for (Placement p : e.placements()) {
                    e.addStep(ExecutionStep.builder().seq(p.getSeq()).box(p.getBox())
                            .result(p.getSeq() == 3 ? StepResult.SKIPPED : StepResult.PLACED).build());
                }
                executionRepository.save(e);
            }
            return job.getId();
        });

        MvcTestResult result = mvc.get().uri("/api/v1/load-jobs/{id}/result", jobId).exchange();
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.planned.palletCount").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.planned.fillRatePct").isEqualTo(50.0);
        assertThat(result).bodyJson().extractingPath("$.actual.palletCount").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.actual.fillRatePct").isEqualTo(3.31); // 8000 ÷ (110 × 110 × 20)
        assertThat(result).bodyJson().extractingPath("$.actual.stabilityScore").isEqualTo(65); // 30 for half + 34.9
        assertThat(result).bodyJson().extractingPath("$.actual.stackHeightCm").isEqualTo(20.0);
        assertThat(result).bodyJson().extractingPath("$.pallets[1].stabilityScore").isEqualTo(100);

        // GET /metrics: the plan's figure, and the loaded one from finished pallets only (DT-86)
        long destinationId = destinationRepository.findByCode("X2").orElseThrow().getId();
        assertThat(mvc.get().uri("/api/v1/metrics?destinationId={id}", destinationId).exchange())
                .bodyJson().extractingPath("$.loading.averageActualFillRatePct").isNull();
        tx.executeWithoutResult(s -> executionRepository.findByLoadJobIdOrderByPalletSeqAsc(jobId).get(0)
                .finish(ExecutionStatus.COMPLETED));
        MvcTestResult metrics = mvc.get().uri("/api/v1/metrics?destinationId={id}", destinationId).exchange();
        assertThat(metrics).bodyJson().extractingPath("$.loading.averageFillRatePct").isEqualTo(50.0);
        assertThat(metrics).bodyJson().extractingPath("$.loading.averageActualFillRatePct").isEqualTo(3.31);

        long unconfirmed = tx.execute(s -> loadJobRepository.save(new LoadJob(
                destinationRepository.findByCode("X2").orElseThrow(), LoadJobCreatedBy.MANUAL)).getId());
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/result", unconfirmed).exchange()).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.error.code").isEqualTo("RESULT_NOT_READY");
        assertThat(mvc.get().uri("/api/v1/load-jobs/{id}/result", 999999).exchange()).hasStatus(HttpStatus.NOT_FOUND);
    }

    /** Plan with n boxes; if started, the first box is placed and the second failed. */
    private long createExecution(long destinationId, int n, boolean started) {
        Destination destination = destinationRepository.findById(destinationId).orElseThrow();
        LoadJob job = loadJobRepository.save(new LoadJob(destination, LoadJobCreatedBy.MANUAL));
        Plan plan = Plan.builder().loadJob(job).strategy(Strategy.A).placedCount(n).unplacedBoxIds(List.of())
                .fillRatePct(bd("50.00")).stabilityScore(80).stackHeightCm(bd("10.0"))
                .centerOfGravity(vec("5.0", "5.0", "5.0")).palletCount(1).build();
        Box[] boxes = new Box[n];
        for (int i = 0; i < n; i++) {
            boxes[i] = boxRepository.save(new Box(null, destination, MeasurementStatus.OK, null,
                    new SizeCm(bd("10.0"), bd("10.0"), bd("10.0")), new SizeCm(bd("10.0"), bd("10.0"), bd("10.0")),
                    OffsetDateTime.now()));
            boxes[i].assignTo(job);
            plan.addPlacement(new Placement(i + 1, 1, boxes[i], vec("10.0", "10.0", "10.0"),
                    vec(String.valueOf(5 + 10 * i), "5.0", "0.0"), 0, 1));
        }
        planRepository.save(plan);
        job.confirm(plan);
        Execution execution = new Execution(job, plan, 1, java.time.LocalDate.now(), 0);
        if (started) {
            execution.start("robot-01");
            execution.addStep(ExecutionStep.builder().seq(1).box(boxes[0]).result(StepResult.PLACED)
                    .actualPosition(vec("5.1", "5.0", "0.0")).actualYawDeg(0).positionErrorCm(bd("0.1")).build());
            execution.addStep(ExecutionStep.builder().seq(2).box(boxes[1]).result(StepResult.FAILED)
                    .errorCode("GRIP_FAILED").build());
        }
        assertThat(execution.getStatus()).isEqualTo(started ? ExecutionStatus.RUNNING : ExecutionStatus.READY);
        return executionRepository.save(execution).getId();
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static Vec3Cm vec(String x, String y, String z) {
        return new Vec3Cm(bd(x), bd(y), bd(z));
    }
}
