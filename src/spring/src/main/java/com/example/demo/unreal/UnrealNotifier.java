package com.example.demo.unreal;

import com.example.demo.common.ApiDtos.Vec3CmDto;
import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Execution;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.SizeCm;
import com.example.demo.plan.PlanDtos.PlacementDto;
import com.example.demo.unreal.UnrealDtos.BoxSpawn;
import com.example.demo.unreal.UnrealDtos.ExecutionAssign;
import com.example.demo.unreal.UnrealDtos.ExecutionCancel;
import com.example.demo.unreal.UnrealDtos.LoadJobRef;
import com.example.demo.unreal.UnrealDtos.PalletSize;
import com.example.demo.unreal.UnrealDtos.PalletSwapRequest;
import com.example.demo.unreal.UnrealDtos.PlanPreview;
import com.example.demo.unreal.UnrealDtos.PreviewCell;
import com.example.demo.unreal.UnrealDtos.StepAssign;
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
                nominalAlong(size, box.getNominal()), box.getStatus(), box.getReason()));
    }

    /** Vision reports the long side first, the QR need not: turned so Unreal can draw one size over the other. */
    private static Vec3CmDto nominalAlong(SizeCm size, SizeCm nominal) {
        if (nominal == null) {
            return null;
        }
        boolean turned = (size.getW().compareTo(size.getD()) >= 0) != (nominal.getW().compareTo(nominal.getD()) >= 0);
        return turned ? new Vec3CmDto(nominal.getD(), nominal.getW(), nominal.getH())
                : new Vec3CmDto(nominal.getW(), nominal.getD(), nominal.getH());
    }

    public void plansReady(LoadJob job, List<Plan> plans) {
        publish("plan.preview", previewOf(job, plans));
    }

    PlanPreview previewOf(LoadJob job, List<Plan> plans) {
        List<PreviewCell> cells = plans.stream()
                .map(p -> new PreviewCell("Cell" + p.getStrategy().name(), p.getId(), p.getStrategy(),
                        p.getPalletCount(), p.getPlacements().stream().map(PlacementDto::of).toList()))
                .toList();
        return new PlanPreview(job.getId(), job.getDestination().getId(), cells);
    }

    /** Confirmed: close the comparison view and hand pallet 1 to the robot. */
    public void confirmed(Execution first) {
        publish("plan.preview.clear", new LoadJobRef(first.getLoadJob().getId()));
        publish("execution.assign", assign(first));
    }

    /** 관제 control (DT-39): RESET, PAUSE, RESUME, SET_SPEED. */
    public void control(Object control) {
        publish("control", control);
    }

    /** After a pallet swap: the next pallet of the same plan. */
    public void assignNext(Execution next) {
        publish("execution.assign", assign(next));
    }

    public void stepAssign(Execution e, Placement p) {
        publish("step.assign", stepAssignOf(e, p));
    }

    StepAssign stepAssignOf(Execution e, Placement p) {
        return new StepAssign(e.getId(), p.getSeq(), p.getBox().getId(), Vec3CmDto.of(p.getSize()),
                Vec3CmDto.of(p.getPosition()), p.getYawDeg());
    }

    /** @param next null when this was the last pallet */
    public void palletSwapRequest(Execution done, Execution next) {
        publish("pallet.swap.request", new PalletSwapRequest(done.getLoadJob().getDestination().getId(), done.getId(),
                done.getPalletId(), next == null ? null : next.getPalletId()));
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
                destinationId, gateway.robotId(destinationId), e.getPalletId(), e.getPalletSeq(),
                e.getPlan().getPalletCount(),
                new PalletSize(job.getPalletType().getLengthCm(), job.getPalletType().getWidthCm()),
                e.placements().stream().map(PlacementDto::of).toList());
    }

    private void publish(String type, Object data) {
        publisher.publishEvent(new Outbound(type, data));
    }
}
