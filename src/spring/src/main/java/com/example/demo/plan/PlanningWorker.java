package com.example.demo.plan;

import com.example.demo.stream.WebNotifier;
import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmDtos;
import com.example.demo.algorithm.AlgorithmDtos.BoxIn;
import com.example.demo.algorithm.AlgorithmDtos.PlanRequest;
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
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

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
    private final WebNotifier webNotifier;
    private final TransactionTemplate tx;

    public PlanningWorker(LoadJobRepository loadJobRepository, BoxRepository boxRepository,
                          PlanRepository planRepository, AlgorithmClient algorithmClient,
                          UnrealNotifier unrealNotifier, WebNotifier webNotifier,
                          PlatformTransactionManager transactionManager) {
        this.loadJobRepository = loadJobRepository;
        this.boxRepository = boxRepository;
        this.planRepository = planRepository;
        this.algorithmClient = algorithmClient;
        this.unrealNotifier = unrealNotifier;
        this.webNotifier = webNotifier;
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

        List<List<AlgorithmDtos.Plan>> palletsPerMode;
        try {
            palletsPerMode = planAllPallets(request);
        } catch (AlgorithmException e) {
            markFailed(loadJobId, requestNo, e.getCode());
            return;
        }

        try {
            tx.executeWithoutResult(status -> currentJob(loadJobId, requestNo).ifPresent(job -> {
                List<Box> boxes = boxRepository.findByLoadJobIdOrderByIdAsc(loadJobId);
                List<Plan> plans = new ArrayList<>();
                for (var pallets : palletsPerMode) {
                    plans.add(planRepository.save(PlanMapper.toPlan(job, boxes, pallets)));
                }
                job.planSucceeded();
                unrealNotifier.plansReady(job, plans);
                webNotifier.plansGenerated(job, plans);
                log.info("Load job {} planned: {} plans", loadJobId, plans.size());
            }));
        } catch (AlgorithmException e) {
            markFailed(loadJobId, requestNo, e.getCode());
        } catch (RuntimeException e) {
            log.error("Saving plans for load job {} failed", loadJobId, e);
            markFailed(loadJobId, requestNo, "PLAN_SAVE_FAILED");
        }
    }

    /**
     * The algorithm plans one pallet per call. Boxes that did not fit go to the next pallet, per mode,
     * until all are placed or a pallet takes none (a box too big for any pallet).
     *
     * @return per mode, the algorithm plan of each pallet in order
     */
    public List<List<AlgorithmDtos.Plan>> planAllPallets(PlanRequest request) {
        Map<Long, BoxIn> byId = request.boxes().stream().collect(Collectors.toMap(BoxIn::boxId, b -> b));
        List<List<AlgorithmDtos.Plan>> result = new ArrayList<>();
        for (AlgorithmDtos.Plan first : algorithmClient.plan(request).plans()) {
            List<AlgorithmDtos.Plan> pallets = new ArrayList<>(List.of(first));
            AlgorithmDtos.Plan last = first;
            while (!unplaced(last).isEmpty() && !last.placements().isEmpty() && pallets.size() < byId.size()) {
                List<BoxIn> rest = unplaced(last).stream().map(byId::get).toList();
                try {
                    last = algorithmClient.plan(new PlanRequest(request.loadJobId(), request.pallet(), rest,
                            List.of(first.mode()))).plans().get(0);
                } catch (AlgorithmException e) {
                    if (!"PLAN_INFEASIBLE".equals(e.getCode())) throw e;
                    break; // none of the rest fits a pallet: they stay unplaced
                }
                pallets.add(last);
            }
            result.add(pallets);
        }
        return result;
    }

    private static List<Long> unplaced(AlgorithmDtos.Plan plan) {
        return plan.unplacedBoxIds() == null ? List.of() : plan.unplacedBoxIds();
    }

    private void markFailed(long loadJobId, int requestNo, String code) {
        tx.executeWithoutResult(status -> currentJob(loadJobId, requestNo).ifPresent(job -> {
            job.planFailed(code);
            webNotifier.planFailed(job, code);
            log.warn("Load job {} plan failed: {}", loadJobId, code);
        }));
    }

    private Optional<LoadJob> currentJob(long loadJobId, int requestNo) {
        return loadJobRepository.findById(loadJobId)
                .filter(job -> job.getPlanRequestNo() == requestNo)
                .filter(job -> job.getStatus() == LoadJobStatus.PLANNING); // cancelled while planning
    }
}
