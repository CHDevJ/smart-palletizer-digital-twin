package com.example.demo.stream;

import com.example.demo.box.BoxDtos.BoxView;
import com.example.demo.domain.Box;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.Plan;
import com.example.demo.execution.ExecutionDtos.Progress;
import com.example.demo.plan.PlanDtos.PlanSummary;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * What the 관제 web hears on GET /stream (DT-38). Like UnrealNotifier, events go out only after the
 * transaction commits, so the web never sees a change that was rolled back.
 */
@Component
public class WebNotifier {

    private final ApplicationEventPublisher publisher;
    private final StreamService stream;

    public WebNotifier(ApplicationEventPublisher publisher, StreamService stream) {
        this.publisher = publisher;
        this.stream = stream;
    }

    public record WebEvent(String name, Long destinationId, Object data) {
    }

    public record BufferUpdated(Long destinationId, long count, int capacity) {
    }

    public record LoadJobRef(Long loadJobId, Long destinationId, int boxCount) {
    }

    public record PlansGenerated(Long loadJobId, Long destinationId, List<PlanSummary> plans) {
    }

    public record PlanFailed(Long loadJobId, Long destinationId, String errorCode) {
    }

    public record PlanConfirmed(Long loadJobId, Long destinationId, Long planId, List<Long> executionIds,
                                List<String> palletIds) {
    }

    public record ExecutionStarted(Long executionId, Long destinationId, String palletId, String robotId,
                                   int palletSeq, int palletCount) {
    }

    public record ExecutionStepEvent(Long executionId, Long destinationId, int seq, Long boxId, String result,
                                     String errorCode, Progress progress) {
    }

    /** @param nextPalletId null after the last pallet: the load job is completed */
    public record PalletCompleted(Long executionId, Long destinationId, String palletId, String nextPalletId,
                                  Progress progress) {
    }

    public record PalletSwapped(Long destinationId, Long executionId, String removedPalletId, String newPalletId) {
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWebEvent(WebEvent e) {
        stream.publish(e.name(), e.destinationId(), e.data());
    }

    /** Measured, rejected or excluded; the same shape as GET /boxes/{boxId}. */
    public void boxUpdated(Box box, long bufferCount) {
        Long destinationId = box.getDestination() == null ? null : box.getDestination().getId();
        publish("box.updated", destinationId, BoxView.of(box));
        if (destinationId != null) {
            bufferUpdated(box, bufferCount);
        }
    }

    public void bufferUpdated(Box box, long bufferCount) {
        publish("buffer.updated", box.getDestination().getId(), new BufferUpdated(box.getDestination().getId(),
                bufferCount, box.getDestination().getBufferCapacity()));
    }

    public void loadJobCreated(LoadJob job) {
        publish("load-job.created", destination(job), new LoadJobRef(job.getId(), destination(job), job.getBoxes().size()));
    }

    public void loadJobCancelled(LoadJob job) {
        publish("load-job.cancelled", destination(job), new LoadJobRef(job.getId(), destination(job), 0));
    }

    public void plansGenerated(LoadJob job, List<Plan> plans) {
        publish("plan.generated", destination(job), new PlansGenerated(job.getId(), destination(job),
                plans.stream().map(PlanSummary::of).toList()));
    }

    public void planFailed(LoadJob job, String errorCode) {
        publish("plan.failed", destination(job), new PlanFailed(job.getId(), destination(job), errorCode));
    }

    public void planConfirmed(LoadJob job, Plan plan, List<Execution> executions) {
        publish("plan.confirmed", destination(job), new PlanConfirmed(job.getId(), destination(job), plan.getId(),
                executions.stream().map(Execution::getId).toList(),
                executions.stream().map(Execution::getPalletId).toList()));
    }

    public void executionStarted(Execution e) {
        publish("execution.started", destination(e.getLoadJob()), new ExecutionStarted(e.getId(),
                destination(e.getLoadJob()), e.getPalletId(), e.getRobotId(), e.getPalletSeq(),
                e.getPlan().getPalletCount()));
    }

    /** A box placed or failed by the robot, or skipped by the server. */
    public void executionStep(Execution e, ExecutionStep step) {
        publish("execution.step", destination(e.getLoadJob()), new ExecutionStepEvent(e.getId(),
                destination(e.getLoadJob()), step.getSeq(), step.getBox().getId(), step.getResult().name(),
                step.getErrorCode(), Progress.of(e)));
    }

    public void palletCompleted(Execution e, Execution next) {
        publish("pallet.completed", destination(e.getLoadJob()), new PalletCompleted(e.getId(),
                destination(e.getLoadJob()), e.getPalletId(), next == null ? null : next.getPalletId(), Progress.of(e)));
    }

    public void palletSwapped(Execution done, String removedPalletId, String newPalletId) {
        publish("pallet.swapped", destination(done.getLoadJob()), new PalletSwapped(destination(done.getLoadJob()),
                done.getId(), removedPalletId, newPalletId));
    }

    /** A picture arrived from Unreal: plan.image (DT-42), execution.image, box.image (DT-45). */
    public void image(String name, Long destinationId, Object image) {
        publish(name, destinationId, image);
    }

    /** Pause/speed changed or reset; for every destination. */
    public void control(Object state) {
        publish("control", null, state);
    }

    private static Long destination(LoadJob job) {
        return job.getDestination().getId();
    }

    private void publish(String name, Long destinationId, Object data) {
        publisher.publishEvent(new WebEvent(name, destinationId, data));
    }
}
