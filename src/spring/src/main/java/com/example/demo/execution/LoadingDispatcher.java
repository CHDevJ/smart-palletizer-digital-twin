package com.example.demo.execution;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.Placement;
import com.example.demo.domain.StepResult;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.unreal.UnrealNotifier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Real loading of a confirmed plan (DT-34). The plan's coordinates are kept; boxes arrive in any order,
 * so the server picks a box whose supporting boxes are already placed and sends it with step.assign,
 * one at a time per pallet. When nothing is left on the pallet it asks Unreal to swap pallets.
 */
@Service
@RequiredArgsConstructor
public class LoadingDispatcher {

    /** Two faces touch when their heights differ by less than this (cm, plan values have one decimal). */
    private static final BigDecimal TOUCH_CM = new BigDecimal("0.05");

    private final ExecutionRepository executionRepository;
    private final LoadJobRepository loadJobRepository;
    private final UnrealNotifier notifier;

    /** A measured box entered the line (or was rejected); the pallet it belongs to may move on. */
    @Transactional
    public void boxArrived(Box box) {
        if (box.getLoadJob() == null) {
            return;
        }
        loadJobRepository.findWithLockById(box.getLoadJob().getId()); // same lock as Unreal reports
        current(box.getLoadJob().getId()).ifPresent(this::advance);
    }

    /** The pallet being loaded: the first one that is not finished. */
    public Optional<Execution> current(Long loadJobId) {
        return executionRepository.findByLoadJobIdOrderByPalletSeqAsc(loadJobId).stream()
                .filter(e -> e.getStatus() == ExecutionStatus.READY || e.getStatus() == ExecutionStatus.RUNNING)
                .findFirst();
    }

    /** Sends the next box that can be placed, or finishes the pallet when every box is accounted for. */
    public void advance(Execution e) {
        if (e.getStatus() != ExecutionStatus.RUNNING || e.getDispatchedSeq() != null) {
            return;
        }
        skipUnplaceable(e);
        Set<Integer> reported = reportedSeqs(e);
        List<Placement> placements = e.placements();
        Optional<Placement> next = placements.stream()
                .filter(p -> !reported.contains(p.getSeq()))
                .filter(p -> p.getBox().getStatus() == BoxStatus.BUFFERED)
                .filter(p -> supporters(p, placements).stream().allMatch(s -> s.getBox().getStatus() == BoxStatus.PLACED))
                .min(Comparator.comparingInt(Placement::getSeq));
        if (next.isPresent()) {
            e.dispatched(next.get().getSeq());
            notifier.stepAssign(e, next.get());
        } else if (reported.size() == placements.size()) {
            finishPallet(e);
        }
    }

    /**
     * A rejected or failed box leaves a hole; boxes planned on top of it can never be placed.
     * shortcut: they are recorded as SKIPPED (not loaded); re-planning the rest around fixed boxes needs the
     * algorithm to accept already placed boxes (DT-34, next step).
     */
    private void skipUnplaceable(Execution e) {
        Set<Integer> reported = reportedSeqs(e);
        List<Placement> placements = e.placements();
        Set<Placement> out = new HashSet<>();
        for (Placement p : placements.stream().sorted(Comparator.comparing(p -> p.getPosition().getZ())).toList()) {
            BoxStatus status = p.getBox().getStatus();
            boolean boxOut = status == BoxStatus.REJECTED || status == BoxStatus.FAILED;
            boolean noSupport = supporters(p, placements).stream().anyMatch(out::contains);
            if (!boxOut && !noSupport) {
                continue;
            }
            out.add(p);
            if (!reported.contains(p.getSeq())) {
                e.addStep(ExecutionStep.builder().seq(p.getSeq()).box(p.getBox()).result(StepResult.SKIPPED)
                        .errorCode(boxOut ? "BOX_" + status.name() : "NO_SUPPORT").build());
                if (!boxOut) {
                    p.getBox().markFailed();
                }
            }
        }
    }

    private void finishPallet(Execution e) {
        e.finish(ExecutionStatus.COMPLETED);
        Optional<Execution> next = executionRepository.findByLoadJobIdOrderByPalletSeqAsc(e.getLoadJob().getId())
                .stream().filter(x -> x.getPalletSeq() == e.getPalletSeq() + 1).findFirst();
        if (next.isEmpty()) {
            e.getLoadJob().changeStatus(LoadJobStatus.COMPLETED);
        }
        notifier.palletSwapRequest(e, next.orElse(null));
    }

    /** Unreal swapped the full pallet; hand it the next one. */
    public void palletSwapped(Execution finished) {
        executionRepository.findByLoadJobIdOrderByPalletSeqAsc(finished.getLoadJob().getId()).stream()
                .filter(x -> x.getPalletSeq() == finished.getPalletSeq() + 1)
                .filter(x -> x.getStatus() == ExecutionStatus.READY)
                .findFirst()
                .ifPresent(notifier::assignNext);
    }

    private static Set<Integer> reportedSeqs(Execution e) {
        Set<Integer> seqs = new HashSet<>();
        e.getSteps().forEach(s -> seqs.add(s.getSeq()));
        return seqs;
    }

    /** Placements on the same pallet whose top face touches p's bottom face and overlaps its footprint. */
    static List<Placement> supporters(Placement p, List<Placement> samePallet) {
        BigDecimal bottom = p.getPosition().getZ();
        if (bottom.signum() == 0) {
            return List.of();
        }
        return samePallet.stream()
                .filter(q -> q != p)
                .filter(q -> q.getPosition().getZ().add(q.getSize().getZ()).subtract(bottom).abs().compareTo(TOUCH_CM) < 0)
                .filter(q -> overlaps(q, p))
                .toList();
    }

    /** Footprints overlap with positive area. Position is the bottom center, size is after rotation. */
    private static boolean overlaps(Placement a, Placement b) {
        return overlap1d(a.getPosition().getX(), a.getSize().getX(), b.getPosition().getX(), b.getSize().getX())
                && overlap1d(a.getPosition().getY(), a.getSize().getY(), b.getPosition().getY(), b.getSize().getY());
    }

    private static boolean overlap1d(BigDecimal centerA, BigDecimal sizeA, BigDecimal centerB, BigDecimal sizeB) {
        BigDecimal twiceDistance = centerA.subtract(centerB).abs().multiply(BigDecimal.valueOf(2));
        return twiceDistance.compareTo(sizeA.add(sizeB).subtract(TOUCH_CM)) < 0;
    }

    /** For hello: what Unreal needs again after reconnecting. */
    public List<Execution> currentExecutions() {
        return executionRepository.findByStatusInOrderByIdAsc(List.of(ExecutionStatus.READY, ExecutionStatus.RUNNING))
                .stream().map(Execution::getLoadJob).map(LoadJob::getId).distinct()
                .map(this::current).flatMap(Optional::stream).toList();
    }
}
