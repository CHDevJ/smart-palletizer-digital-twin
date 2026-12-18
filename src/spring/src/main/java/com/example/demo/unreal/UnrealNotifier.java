package com.example.demo.unreal;

import com.example.demo.common.ApiDtos.Vec3CmDto;
import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Execution;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.Plan;
import com.example.demo.domain.SizeCm;
import com.example.demo.plan.PlanDtos.PlacementDto;
import com.example.demo.unreal.UnrealDtos.BoxSpawn;
import com.example.demo.unreal.UnrealDtos.ExecutionAssign;
import com.example.demo.unreal.UnrealDtos.ExecutionCancel;
import com.example.demo.unreal.UnrealDtos.LoadJobRef;
import com.example.demo.unreal.UnrealDtos.PalletSize;
import com.example.demo.unreal.UnrealDtos.PlanPreview;
import com.example.demo.unreal.UnrealDtos.PreviewCell;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * Domain changes -> Unreal messages. Call inside the transaction: the payload is built from entities now
 * (lazy fields still load) and sent only after commit, so a rollback never reaches Unreal.
 */
@Component
public class UnrealNotifier {

    private final ApplicationEventPublisher publisher;
    private final UnrealGateway gateway;

    public UnrealNotifier(ApplicationEventPublisher publisher, UnrealGateway gateway) {
        this.publisher = publisher;
        this.gateway = gateway;
    }

    record Outbound(String type, Object data) {
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOutbound(Outbound message) {
        gateway.send(message.type(), message.data());
    }

    public void boxSpawned(Box box) {
        SizeCm size = box.getMeasured() != null ? box.getMeasured() : box.getNominal();
        Destination destination = box.getDestination(); // null for REJECTED
        publish("box.spawn", new BoxSpawn(box.getId(), box.getTrackingNo(),
                destination == null ? null : destination.getId(), destination == null ? null : destination.getCode(),
                box.getMeshCode(), size == null ? null : new Vec3CmDto(size.getW(), size.getD(), size.getH()),
                box.getStatus(), box.getReason()));
    }

    public void plansReady(LoadJob job, List<Plan> plans) {
        List<PreviewCell> cells = plans.stream()
                .map(p -> new PreviewCell("Cell" + p.getStrategy().name(), p.getId(), p.getStrategy(),
                        placements(p)))
                .toList();
        publish("plan.preview", new PlanPreview(job.getId(), job.getDestination().getId(), cells));
    }

    /** Confirmed: close the comparison view and hand the plan to the robot. */
    public void confirmed(Execution execution) {
        publish("plan.preview.clear", new LoadJobRef(execution.getLoadJob().getId()));
        publish("execution.assign", assign(execution));
    }

    /** @param executionId null when the job was cancelled before confirmation */
    public void cancelled(Long loadJobId, Long executionId) {
        publish("plan.preview.clear", new LoadJobRef(loadJobId));
        if (executionId != null) {
            publish("execution.cancel", new ExecutionCancel(executionId, "CANCELLED_BY_WEB"));
        }
    }

    ExecutionAssign assign(Execution e) {
        LoadJob job = e.getLoadJob();
        Long destinationId = job.getDestination().getId();
        return new ExecutionAssign(e.getId(), job.getId(), e.getPlan().getId(), e.getPlan().getStrategy(),
                destinationId, gateway.robotId(destinationId), e.getPalletId(),
                new PalletSize(job.getPalletType().getLengthCm(), job.getPalletType().getWidthCm()),
                placements(e.getPlan()));
    }

    private static List<PlacementDto> placements(Plan plan) {
        return plan.getPlacements().stream().map(PlacementDto::of).toList();
    }

    private void publish(String type, Object data) {
        publisher.publishEvent(new Outbound(type, data));
    }
}
