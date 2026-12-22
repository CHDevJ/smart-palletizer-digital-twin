package com.example.demo.plan;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.domain.Destination;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.repository.BoxRepository;
import com.example.demo.domain.BoxStatus;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** Confirm a plan, cancel before execution, and the 4xx rules. Uses its own destinations (buffer 3). */
@SpringBootTest
@AutoConfigureMockMvc
class ConfirmCancelTest {

    @Autowired MockMvcTester mvc;
    @Autowired DestinationRepository destinationRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired BoxRepository boxRepository;
    @Autowired ExecutionRepository executionRepository;
    @Autowired TransactionTemplate tx;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void confirmThenCancel() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> PlanFlowTest.fakeResponse(inv.getArgument(0)));
        Destination t1 = destination("T1");
        long job1 = plannedJob("T1", "7101");
        long job2 = plannedJob("T2", "7102");
        long plan1 = firstPlanId(job1);
        long plan2 = firstPlanId(job2);

        assertThat(confirm(job1, plan2)).hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PLAN_NOT_IN_JOB");
        assertThat(confirm(job1, 999999)).hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PLAN_NOT_FOUND");

        MvcTestResult confirmed = confirm(job1, plan1);
        assertThat(confirmed).hasStatusOk();
        assertThat(confirmed).bodyJson().extractingPath("$.status").isEqualTo("CONFIRMED");
        assertThat(confirmed).bodyJson().extractingPath("$.confirmedPlanId").isEqualTo((int) plan1);
        assertThat(confirmed).bodyJson().extractingPath("$.executionId").isNotNull();
        assertThat(confirmed).bodyJson().extractingPath("$.confirmedAt").isNotNull();
        assertThat(confirm(job1, plan1)).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PLAN_ALREADY_CONFIRMED");
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/plans", job1).exchange())
                .hasStatus(HttpStatus.CONFLICT);

        // confirmed but not started: cancel frees the 3 boxes for the next simulation and removes the execution
        MvcTestResult cancelled = cancel(job1);
        assertThat(cancelled).hasStatusOk();
        assertThat(cancelled).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(cancelled).bodyJson().extractingPath("$.boxCount").isEqualTo(0);
        assertThat(cancelled).bodyJson().extractingPath("$.executionId").isNull();
        assertThat(boxRepository.countByDestinationIdAndStatus(t1.getId(), BoxStatus.EXPECTED)).isEqualTo(3);
        assertThat(cancel(job1)).hasStatusOk();
        assertThat(confirm(job1, plan1)).hasStatus(HttpStatus.CONFLICT);
        assertThat(mvc.post().uri("/api/v1/load-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationId\":" + t1.getId() + "}").exchange())
                .hasStatus(HttpStatus.CREATED).bodyJson().extractingPath("$.boxCount").isEqualTo(3);

        // execution started: cannot cancel
        assertThat(confirm(job2, plan2)).hasStatusOk();
        tx.executeWithoutResult(s -> loadJobRepository.findById(job2).orElseThrow()
                .changeStatus(LoadJobStatus.EXECUTING));
        assertThat(cancel(job2)).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.error.code").isEqualTo("EXECUTION_IN_PROGRESS");

        // still planning: cannot confirm, can cancel
        long planning = loadJobRepository.save(new LoadJob(destination("T3"), LoadJobCreatedBy.MANUAL)).getId();
        assertThat(confirm(planning, plan1)).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PLANS_NOT_READY");
        assertThat(cancel(planning)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");

        assertThat(cancel(999999)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.post().uri("/api/v1/load-jobs/{id}/confirm", job2).contentType(MediaType.APPLICATION_JSON)
                .content("{}").exchange()).hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.error.code").isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void secondJobOfTheDayContinuesPalletIds() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> PlanFlowTest.fakeResponse(inv.getArgument(0)));
        destinationRepository.save(new Destination("T4", "테스트 T4", 9, // room for every job's boxes
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long first = plannedJob("T4", "7111");
        assertThat(confirm(first, firstPlanId(first))).hasStatusOk();
        long second = plannedJob("T4", "7112");
        assertThat(confirm(second, firstPlanId(second))).hasStatusOk();

        String prefix = com.example.demo.domain.Execution.palletIdPrefix(java.time.LocalDate.now(), "T4");
        assertThat(executionRepository.findByLoadJobIdOrderByPalletSeqAsc(first).get(0).getPalletId())
                .isEqualTo(prefix + "01");
        var secondPallet = executionRepository.findByLoadJobIdOrderByPalletSeqAsc(second).get(0);
        assertThat(secondPallet.getPalletSeq()).isEqualTo(1);
        assertThat(secondPallet.getPalletId()).isEqualTo(prefix + "02");

        // cancel deletes the first job's pallet; the next job must not reuse -02
        assertThat(cancel(first)).hasStatusOk();
        long third = plannedJob("T4", "7113");
        assertThat(confirm(third, firstPlanId(third))).hasStatusOk();
        assertThat(executionRepository.findByLoadJobIdOrderByPalletSeqAsc(third).get(0).getPalletId())
                .isEqualTo(prefix + "03");
    }

    private Destination destination(String code) {
        return destinationRepository.findByCode(code).orElseGet(() -> destinationRepository.save(
                new Destination(code, "테스트 " + code, 3, destinationRepository.findByCode("A").orElseThrow()
                        .getPalletType())));
    }

    private long plannedJob(String code, String prefix) throws Exception {
        return PlanFlowTest.plannedJob(mvc, loadJobRepository, destination(code).getId(), code, prefix, 3);
    }

    private long firstPlanId(long jobId) throws Exception {
        MvcTestResult plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", jobId).exchange();
        return ((Number) JsonPath.read(plans.getResponse().getContentAsString(), "$.items[0].planId")).longValue();
    }

    private MvcTestResult confirm(long jobId, long planId) {
        return mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":" + planId + ",\"confirmedBy\":\"operator01\"}").exchange();
    }

    private MvcTestResult cancel(long jobId) {
        return mvc.post().uri("/api/v1/load-jobs/{id}/cancel", jobId).exchange();
    }
}
