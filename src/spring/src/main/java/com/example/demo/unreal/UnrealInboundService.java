package com.example.demo.unreal;

import com.example.demo.domain.BoxStatus;
import com.example.demo.repository.BoxRepository;
import com.example.demo.stream.WebNotifier;
import com.example.demo.common.ApiDtos.Vec3CmDto;
import com.example.demo.domain.Box;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.Placement;
import com.example.demo.domain.StepResult;
import com.example.demo.domain.Vec3Cm;
import com.example.demo.execution.ExecutionDtos.Progress;
import com.example.demo.execution.LoadingDispatcher;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.repository.PlanRepository;
import com.example.demo.unreal.UnrealDtos.ExecutionCompleted;
import com.example.demo.unreal.UnrealDtos.ExecutionStarted;
import com.example.demo.unreal.UnrealDtos.Hello;
import com.example.demo.unreal.UnrealDtos.PalletSwapped;
import com.example.demo.unreal.UnrealDtos.StepReport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** Handles Unreal -> backend messages. Errors are {@link UnrealException} and go back in the ack. */
@Service
@RequiredArgsConstructor
public class UnrealInboundService {

    private final ExecutionRepository executionRepository;
    private final LoadJobRepository loadJobRepository;
    private final UnrealGateway gateway;
    private final UnrealNotifier notifier;
    private final LoadingDispatcher dispatcher;
    private final WebNotifier webNotifier;
    private final BoxRepository boxRepository;
    private final PlanRepository planRepository;

    /**
     * @return to send again after the ack: plan.preview of each job waiting for confirmation (so Unreal can take the
     * plan pictures it missed, DT-45), execution.assign of each pallet being loaded, and its pending step.assign
     */
    @Transactional(readOnly = true)
    public List<UnrealNotifier.Outbound> hello(Hello hello) {
        if (hello.robots() != null) {
            hello.robots().forEach(r -> gateway.registerRobot(r.destinationId(), r.robotId()));
        }
        List<UnrealNotifier.Outbound> resend = new ArrayList<>();
        for (LoadJob job : loadJobRepository.findByStatusIn(List.of(LoadJobStatus.PLANNED))) {
            resend.add(new UnrealNotifier.Outbound("plan.preview",
                    notifier.previewOf(job, planRepository.findByLoadJobIdOrderByStrategyAsc(job.getId()))));
        }
        for (Execution e : dispatcher.currentExecutions()) {
            resend.add(new UnrealNotifier.Outbound("execution.assign", notifier.assign(e)));
            e.placements().stream().filter(p -> Integer.valueOf(p.getSeq()).equals(e.getDispatchedSeq())).findFirst()
                    .ifPresent(p -> resend.add(new UnrealNotifier.Outbound("step.assign", notifier.stepAssignOf(e, p))));
        }
        return resend;
    }

    @Transactional
    public void started(ExecutionStarted m) {
        Execution e = lockedExecution(m.executionId());
        if (e.getStatus() == ExecutionStatus.RUNNING) {
            return; // re-sent after a lost ack
        }
        if (e.getStatus() != ExecutionStatus.READY) {
            throw new UnrealException("EXECUTION_NOT_READY", "execution is " + e.getStatus());
        }
        e.start(m.robotId());
        e.getLoadJob().changeStatus(LoadJobStatus.EXECUTING);
        webNotifier.executionStarted(e);
        dispatcher.advance(e);
    }

    @Transactional
    public Progress step(StepReport m) {
        Execution e = lockedExecution(m.executionId());
        if (m.seq() == null || m.result() == null) {
            throw new UnrealException("BAD_MESSAGE", "seq and result are required");
        }
        if (e.getStatus() != ExecutionStatus.RUNNING) {
            throw new UnrealException("EXECUTION_NOT_RUNNING", "execution is " + e.getStatus());
        }
        if (e.getSteps().stream().anyMatch(s -> s.getSeq() == m.seq())) {
            throw new UnrealException("STEP_ALREADY_REPORTED", "seq " + m.seq() + " already reported");
        }
        if (!m.seq().equals(e.getDispatchedSeq())) {
            throw new UnrealException("STEP_NOT_ASSIGNED", "seq " + m.seq() + " was not sent with step.assign");
        }
        Placement planned = e.placements().stream()
                .filter(p -> p.getSeq() == m.seq()).findFirst()
                .orElseThrow(() -> new UnrealException("STEP_NOT_IN_PLAN", "no seq " + m.seq() + " in the plan"));
        Box box = planned.getBox();
        if (m.boxId() != null && !box.getId().equals(m.boxId())) {
            throw new UnrealException("BOX_MISMATCH", "seq " + m.seq() + " is box " + box.getId());
        }
        Vec3Cm actual = toVec(m.actualPositionCm());
        ExecutionStep step = ExecutionStep.builder()
                .seq(m.seq()).box(box).result(m.result())
                .actualPosition(actual).actualYawDeg(m.actualYawDeg())
                .positionErrorCm(distance(planned.getPosition(), actual))
                .errorCode(m.errorCode()).pickedAt(m.pickedAt()).placedAt(m.placedAt())
                .build();
        e.addStep(step);
        // SKIPPED counts as FAILED for the box: it is not on the pallet.
        if (m.result() == StepResult.PLACED) {
            box.markPlaced();
        } else {
            box.markFailed();
        }
        e.dispatched(null);
        webNotifier.executionStep(e, step);
        webNotifier.bufferUpdated(box, boxRepository.countByDestinationIdAndStatus(box.getDestination().getId(),
                BoxStatus.BUFFERED));
        dispatcher.advance(e);
        return Progress.of(e);
    }

    /** The server finishes a pallet itself once every box is placed or skipped; this only confirms it. */
    @Transactional
    public Progress completed(ExecutionCompleted m) {
        Execution e = lockedExecution(m.executionId());
        if (e.getStatus() != ExecutionStatus.COMPLETED && e.getStatus() != ExecutionStatus.FAILED) {
            throw new UnrealException("EXECUTION_NOT_FINISHED", "boxes are still to be placed on this pallet");
        }
        return Progress.of(e);
    }

    @Transactional
    public void palletSwapped(PalletSwapped m) {
        Execution e = lockedExecution(m.executionId());
        if (e.getStatus() != ExecutionStatus.COMPLETED) {
            throw new UnrealException("EXECUTION_NOT_FINISHED", "execution is " + e.getStatus());
        }
        webNotifier.palletSwapped(e, m.removedPalletId(), m.newPalletId());
        dispatcher.palletSwapped(e);
    }

    /** Locks the load job row first, like confirm/cancel, so a web cancel and execution.started cannot interleave. */
    private Execution lockedExecution(Long executionId) {
        if (executionId == null) {
            throw new UnrealException("BAD_MESSAGE", "executionId is required");
        }
        Long loadJobId = executionRepository.findLoadJobIdById(executionId).orElseThrow(() -> notFound(executionId));
        loadJobRepository.findWithLockById(loadJobId);
        return executionRepository.findById(executionId).orElseThrow(() -> notFound(executionId));
    }

    private static UnrealException notFound(Long executionId) {
        return new UnrealException("EXECUTION_NOT_FOUND", "no execution " + executionId);
    }

    private static Vec3Cm toVec(Vec3CmDto v) {
        if (v == null || v.x() == null || v.y() == null || v.z() == null) {
            return null;
        }
        return new Vec3Cm(scale1(v.x()), scale1(v.y()), scale1(v.z()));
    }

    static BigDecimal distance(Vec3Cm planned, Vec3Cm actual) {
        if (planned == null || actual == null) {
            return null;
        }
        BigDecimal dx = actual.getX().subtract(planned.getX());
        BigDecimal dy = actual.getY().subtract(planned.getY());
        BigDecimal dz = actual.getZ().subtract(planned.getZ());
        BigDecimal squared = dx.multiply(dx).add(dy.multiply(dy)).add(dz.multiply(dz));
        return scale1(squared.sqrt(MathContext.DECIMAL64));
    }

    private static BigDecimal scale1(BigDecimal v) {
        return v.setScale(1, RoundingMode.HALF_UP);
    }
}
