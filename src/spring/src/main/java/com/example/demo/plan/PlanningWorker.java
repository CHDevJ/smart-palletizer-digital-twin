package com.example.demo.plan;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmDtos.PlanRequest;
import com.example.demo.algorithm.AlgorithmDtos.PlanResponse;
import com.example.demo.algorithm.AlgorithmException;
import com.example.demo.algorithm.PlanMapper;
import com.example.demo.domain.Box;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.Plan;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.repository.PlanRepository;
import com.example.demo.unreal.UnrealNotifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Runs a planning round in the background: reads the job's boxes, calls the algorithm server
 * (outside any transaction, up to 30s) and stores the three plans.
 * A round whose request number is no longer current is discarded.
 */
@Slf4j
@Component
public class PlanningWorker {

    private final LoadJobRepository loadJobRepository;
    private final BoxRepository boxRepository;
    private final PlanRepository planRepository;
    private final AlgorithmClient algorithmClient;
    private final UnrealNotifier unrealNotifier;
    private final TransactionTemplate tx;

    public PlanningWorker(LoadJobRepository loadJobRepository, BoxRepository boxRepository,
                          PlanRepository planRepository, AlgorithmClient algorithmClient,
                          UnrealNotifier unrealNotifier,
                          PlatformTransactionManager transactionManager) {
        this.loadJobRepository = loadJobRepository;
        this.boxRepository = boxRepository;
        this.planRepository = planRepository;
        this.algorithmClient = algorithmClient;
        this.unrealNotifier = unrealNotifier;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPlanRequested(PlanRequestedEvent event) {
        run(event.loadJobId(), event.requestNo());
    }

    void run(long loadJobId, int requestNo) {
        PlanRequest request = tx.execute(status -> currentJob(loadJobId, requestNo)
                .map(job -> PlanMapper.toRequest(job, boxRepository.findByLoadJobIdOrderByIdAsc(loadJobId)))
                .orElse(null));
        if (request == null) {
            return;
        }

        PlanResponse response;
        try {
            response = algorithmClient.plan(request);
        } catch (AlgorithmException e) {
            markFailed(loadJobId, requestNo, e.getCode());
            return;
        }

        try {
            tx.executeWithoutResult(status -> currentJob(loadJobId, requestNo).ifPresent(job -> {
                List<Box> boxes = boxRepository.findByLoadJobIdOrderByIdAsc(loadJobId);
                List<Plan> plans = new ArrayList<>();
                for (var source : response.plans()) {
                    plans.add(planRepository.save(PlanMapper.toPlan(job, boxes, source)));
                }
                job.planSucceeded();
                unrealNotifier.plansReady(job, plans);
                log.info("Load job {} planned: {} plans", loadJobId, response.plans().size());
            }));
        } catch (AlgorithmException e) {
            markFailed(loadJobId, requestNo, e.getCode());
        } catch (RuntimeException e) {
            log.error("Saving plans for load job {} failed", loadJobId, e);
            markFailed(loadJobId, requestNo, "PLAN_SAVE_FAILED");
        }
    }

    private void markFailed(long loadJobId, int requestNo, String code) {
        tx.executeWithoutResult(status -> currentJob(loadJobId, requestNo).ifPresent(job -> {
            job.planFailed(code);
            log.warn("Load job {} plan failed: {}", loadJobId, code);
        }));
    }

    private Optional<LoadJob> currentJob(long loadJobId, int requestNo) {
        return loadJobRepository.findById(loadJobId)
                .filter(job -> job.getPlanRequestNo() == requestNo)
                .filter(job -> job.getStatus() == LoadJobStatus.PLANNING); // cancelled while planning
    }
}
