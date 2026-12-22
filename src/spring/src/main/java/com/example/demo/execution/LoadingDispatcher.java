package com.example.demo.execution;

import com.example.demo.stream.WebNotifier;
import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmDtos;
import com.example.demo.algorithm.AlgorithmException;
import com.example.demo.algorithm.PlanMapper;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Placement;
import com.example.demo.domain.StepResult;
import com.example.demo.domain.Vec3Cm;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.unreal.UnrealNotifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Real loading of a confirmed plan (DT-34). The plan's coordinates are kept; boxes arrive in any order,
 * so the server picks a box whose supporting boxes are already placed and sends it with step.assign,
 * one at a time per pallet. When nothing is left on the pallet it asks Unreal to swap pallets.
 * Boxes that lose their support to a rejected box are re-planned around the rest.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoadingDispatcher {

    /** Two faces touch when their heights differ by less than this (cm, plan values have one decimal). */
    private static final BigDecimal TOUCH_CM = new BigDecimal("0.05");
    /**
     * A box still rests on one whose top is up to this far below its bottom: PCT plans heights on a 1 cm grid,
     * so its boxes float up to 1 cm above the real top under them (DT-66).
     */
    private static final BigDecimal SUPPORT_GAP_CM = BigDecimal.ONE;
    /** Below this share of its footprint on boxes that are still there, a box is re-planned (algorithm's lowest limit). */
    private static final double MIN_SUPPORT = 0.6;
    /** Beyond this difference on any side a measured box no longer fits its spot (vision's SIZE_LIMIT_CM). */
    private static final BigDecimal REPLAN_OVER_CM = BigDecimal.ONE;

    private final ExecutionRepository executionRepository;
    private final LoadJobRepository loadJobRepository;
    private final UnrealNotifier notifier;
    private final AlgorithmClient algorithmClient;
    private final WebNotifier webNotifier;
    private final ApplicationEventPublisher events;

    /**
     * A box was measured, rejected or excluded; the pallet it belongs to may move on. That happens in moveOn after
     * the caller's transaction commits (BoxUpdateListener), so a re-plan does not hold up its response (DT-71).
     */
    public void boxUpdated(Box box) {
        if (box.getLoadJob() != null) {
            events.publishEvent(new BoxUpdatedEvent(box.getLoadJob().getId()));
        }
    }

    /** New transaction: it runs right after another one committed, possibly on the same thread. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void moveOn(long loadJobId) {
        loadJobRepository.findWithLockById(loadJobId); // same lock as Unreal reports
        current(loadJobId).ifPresent(this::advance);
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
        handleHoles(e);
        Set<Integer> reported = reportedSeqs(e);
        List<Placement> placements = e.placements();
        Optional<Placement> next = placements.stream()
                .filter(p -> !reported.contains(p.getSeq()))
                .filter(p -> p.getBox().getStatus() == BoxStatus.BUFFERED)
                .filter(p -> beneath(p, placements).stream()
                        .allMatch(q -> q.getBox().getStatus() == BoxStatus.PLACED))
                .min(Comparator.comparingInt(Placement::getSeq));
        if (next.isPresent()) {
            e.dispatched(next.get().getSeq());
            notifier.stepAssign(e, next.get());
        } else if (reported.size() == placements.size()) {
            finishPallet(e);
        }
    }

    /**
     * A rejected or failed box leaves a hole, and boxes planned on top of it lose their support.
     * Those are re-planned around every box that keeps its spot (placed, or planned and still coming),
     * in the plan's mode. What does not fit goes to a later pallet of the plan, or a new one (DT-75); only a box
     * that fits no pallet, or that is left when the algorithm fails, is recorded as SKIPPED (not loaded).
     * shortcut: the algorithm is called inside the transaction that holds the load job lock, once per pallet tried;
     * move the calls out of it if they get slow again (DT-74).
     */
    private void handleHoles(Execution e) {
        Set<Integer> reported = reportedSeqs(e);
        List<Placement> placements = e.placements();
        Set<Placement> resized = applyMeasuredSizes(placements, reported);
        Set<Placement> out = new HashSet<>();
        List<Placement> stranded = new ArrayList<>();
        for (Placement p : placements.stream().sorted(Comparator.comparing(p -> p.getPosition().getZ())).toList()) {
            if (isOut(p)) {
                out.add(p);
                if (!reported.contains(p.getSeq())) {
                    skip(e, p, "BOX_" + p.getBox().getStatus().name());
                }
            } else if (resized.contains(p)) {
                stranded.add(p);
            } else if (!reported.contains(p.getSeq()) && p.getPosition().getZ().signum() > 0
                    && supportRatio(p, supporters(p, placements).stream()
                    .filter(s -> !out.contains(s) && !stranded.contains(s)).toList()) < MIN_SUPPORT) {
                stranded.add(p);
            }
        }
        if (stranded.isEmpty()) {
            return;
        }
        List<Placement> left = new ArrayList<>(stranded);
        try {
            moveOnto(e.getPalletSeq(), left, findSpots(e, left,
                    placements.stream().filter(p -> !out.contains(p) && !stranded.contains(p)).toList()));
            carryOver(e, left);
        } catch (AlgorithmException ex) {
            log.warn("Re-plan of execution {} failed ({}), skipping {} boxes", e.getId(), ex.getCode(), left.size());
        }
        for (Placement p : left) {
            skip(e, p, "NO_SUPPORT");
            p.getBox().markFailed();
        }
    }

    /** Puts boxes that no longer fit their pallet on the job's later pallets, then on new ones (DT-75). */
    private void carryOver(Execution e, List<Placement> left) {
        for (Execution later : executionRepository.findByLoadJobIdOrderByPalletSeqAsc(e.getLoadJob().getId())) {
            if (later.getPalletSeq() > e.getPalletSeq() && !left.isEmpty()) {
                moveOnto(later.getPalletSeq(), left, findSpots(e, left,
                        later.placements().stream().filter(p -> !isOut(p)).toList()));
            }
        }
        while (!left.isEmpty()) {
            Map<Long, AlgorithmDtos.Placement> spots = findSpots(e, left, List.of());
            if (spots.isEmpty()) {
                return; // too big for any pallet
            }
            LocalDate today = LocalDate.now();
            int seq = e.getPlan().addPallet();
            int number = executionRepository.lastPalletNumber(
                    Execution.palletIdPrefix(today, e.getLoadJob().getDestination().getCode())) + 1;
            executionRepository.save(new Execution(e.getLoadJob(), e.getPlan(), seq, today, number - seq));
            moveOnto(seq, left, spots);
        }
    }

    /** Spots for the boxes around the ones that keep theirs, by box id; a box that does not fit is missing. */
    private Map<Long, AlgorithmDtos.Placement> findSpots(Execution e, List<Placement> boxes, List<Placement> keep) {
        PalletType pallet = e.getLoadJob().getPalletType();
        Map<Long, AlgorithmDtos.Placement> spots = new HashMap<>();
        try {
            algorithmClient.plan(new AlgorithmDtos.PlanRequest(e.getLoadJob().getId(),
                    new AlgorithmDtos.Pallet(pallet.getLengthCm(), pallet.getWidthCm(), pallet.getMaxStackHeightCm()),
                    boxes.stream().map(p -> PlanMapper.toBoxIn(p.getBox())).toList(),
                    List.of(e.getPlan().getStrategy().algorithmMode()),
                    keep.stream().map(PlanMapper::toFixed).toList()))
                    .plans().get(0).placements().forEach(p -> spots.put(p.boxId(), p));
        } catch (AlgorithmException ex) {
            if (!"PLAN_INFEASIBLE".equals(ex.getCode())) { // that one only means none of them fits
                throw ex;
            }
        }
        return spots;
    }

    /** Moves the boxes that got a spot there and takes them off the list. */
    private static void moveOnto(int palletSeq, List<Placement> left, Map<Long, AlgorithmDtos.Placement> spots) {
        left.removeIf(p -> {
            AlgorithmDtos.Placement spot = spots.get(p.getBox().getId());
            if (spot == null) {
                return false;
            }
            p.carryTo(palletSeq);
            PlanMapper.moveTo(p, spot);
            return true;
        });
    }

    /**
     * Boxes measured OK go on with their measured size, not the QR size the plan was made with (DT-64).
     * Up to REPLAN_OVER_CM off on every side a box keeps its spot (the 1 cm box gap takes it); further off, it is
     * returned to be re-planned. Every box then rests on the real tops under it (measured sizes, PCT's 1 cm grid).
     * shortcut: a box pushed up may end above the pallet's height limit by the sum of the differences under it.
     */
    private Set<Placement> applyMeasuredSizes(List<Placement> placements, Set<Integer> reported) {
        Map<Placement, List<Placement>> restsOn = new HashMap<>();
        Map<Placement, List<Placement>> under = new HashMap<>(); // also those it does not touch but could sink into
        placements.stream().filter(p -> !reported.contains(p.getSeq())).forEach(p -> {
            restsOn.put(p, supporters(p, placements));
            under.put(p, beneath(p, placements));
        });
        Set<Placement> resized = new HashSet<>();
        for (Placement p : restsOn.keySet()) {
            Vec3Cm measured = measuredSize(p);
            if (measured == null || sameSize(measured, p.getSize())) {
                continue;
            }
            if (maxDiff(measured, p.getSize()).compareTo(REPLAN_OVER_CM) > 0) {
                resized.add(p);
            } else {
                p.resize(measured, p.getPosition().getZ());
            }
        }
        // lowest first, so a box rests on the highest real top under it; supports more than SUPPORT_GAP_CM lower drop
        // out of supporters() afterwards and the support ratio decides whether the box is re-planned. A box whose
        // supports are all gone stays where it is: it must be re-planned, not dropped onto a lower box.
        for (Placement p : restsOn.keySet().stream().sorted(Comparator.comparing(p -> p.getPosition().getZ())).toList()) {
            if (resized.contains(p) || restsOn.get(p).stream().allMatch(LoadingDispatcher::isOut)) {
                continue;
            }
            under.get(p).stream().map(LoadingDispatcher::top).max(Comparator.naturalOrder())
                    .filter(top -> top.compareTo(p.getPosition().getZ()) != 0)
                    .ifPresent(top -> p.resize(p.getSize(), top));
        }
        return resized;
    }

    /**
     * Measured size along the placement's x/y/z, long side along the planned long side (vision reports the long
     * side first, QR info need not); null until measured OK.
     */
    private static Vec3Cm measuredSize(Placement p) {
        Box box = p.getBox();
        if (box.getStatus() != BoxStatus.BUFFERED || box.getMeasured() == null) {
            return null;
        }
        var m = box.getMeasured();
        BigDecimal longSide = m.getW().max(m.getD()), shortSide = m.getW().min(m.getD());
        return p.getSize().getX().compareTo(p.getSize().getY()) >= 0
                ? new Vec3Cm(longSide, shortSide, m.getH()) : new Vec3Cm(shortSide, longSide, m.getH());
    }

    private static boolean sameSize(Vec3Cm a, Vec3Cm b) {
        return maxDiff(a, b).signum() == 0;
    }

    private static BigDecimal maxDiff(Vec3Cm a, Vec3Cm b) {
        return a.getX().subtract(b.getX()).abs().max(a.getY().subtract(b.getY()).abs())
                .max(a.getZ().subtract(b.getZ()).abs());
    }

    private static BigDecimal top(Placement p) {
        return p.getPosition().getZ().add(p.getSize().getZ());
    }

    /** Not coming onto the pallet any more. */
    private static boolean isOut(Placement p) {
        BoxStatus status = p.getBox().getStatus();
        return status == BoxStatus.REJECTED || status == BoxStatus.FAILED;
    }

    private static double supportRatio(Placement p, List<Placement> below) {
        double area = below.stream().mapToDouble(q -> overlapLength(p, q, true) * overlapLength(p, q, false)).sum();
        return area / (p.getSize().getX().doubleValue() * p.getSize().getY().doubleValue());
    }

    private static double overlapLength(Placement a, Placement b, boolean xAxis) {
        double ca = (xAxis ? a.getPosition().getX() : a.getPosition().getY()).doubleValue();
        double cb = (xAxis ? b.getPosition().getX() : b.getPosition().getY()).doubleValue();
        double ha = (xAxis ? a.getSize().getX() : a.getSize().getY()).doubleValue() / 2;
        double hb = (xAxis ? b.getSize().getX() : b.getSize().getY()).doubleValue() / 2;
        return Math.max(0, Math.min(ca + ha, cb + hb) - Math.max(ca - ha, cb - hb));
    }

    private void skip(Execution e, Placement p, String errorCode) {
        ExecutionStep step = ExecutionStep.builder().seq(p.getSeq()).box(p.getBox()).result(StepResult.SKIPPED)
                .errorCode(errorCode).build();
        e.addStep(step);
        webNotifier.executionStep(e, step);
    }

    private void finishPallet(Execution e) {
        e.finish(ExecutionStatus.COMPLETED);
        Optional<Execution> next = executionRepository.findByLoadJobIdOrderByPalletSeqAsc(e.getLoadJob().getId())
                .stream().filter(x -> x.getPalletSeq() == e.getPalletSeq() + 1).findFirst();
        if (next.isEmpty()) {
            e.getLoadJob().changeStatus(LoadJobStatus.COMPLETED);
        }
        notifier.palletSwapRequest(e, next.orElse(null));
        webNotifier.palletCompleted(e, next.orElse(null));
    }

    /**
     * Unreal swapped the full pallet; hand it the next one. After a job's last pallet that is the line's next
     * confirmed job, whose assign Unreal refused with ROBOT_BUSY when it was confirmed.
     */
    public void palletSwapped(Execution finished) {
        Long destinationId = finished.getLoadJob().getDestination().getId();
        executionRepository.findByLoadJobIdOrderByPalletSeqAsc(finished.getLoadJob().getId()).stream()
                .filter(x -> x.getPalletSeq() == finished.getPalletSeq() + 1)
                .findFirst()
                .or(() -> currentExecutions().stream()
                        .filter(x -> x.getLoadJob().getDestination().getId().equals(destinationId)).findFirst())
                .filter(x -> x.getStatus() == ExecutionStatus.READY)
                .ifPresent(notifier::assignNext);
    }

    private static Set<Integer> reportedSeqs(Execution e) {
        Set<Integer> seqs = new HashSet<>();
        e.getSteps().forEach(s -> seqs.add(s.getSeq()));
        return seqs;
    }

    /** Placements on the same pallet whose top is at p's bottom or up to SUPPORT_GAP_CM under it, overlapping its footprint. */
    static List<Placement> supporters(Placement p, List<Placement> samePallet) {
        BigDecimal bottom = p.getPosition().getZ();
        if (bottom.signum() == 0) {
            return List.of();
        }
        return samePallet.stream()
                .filter(q -> q != p)
                .filter(q -> {
                    BigDecimal gap = bottom.subtract(top(q));
                    return gap.compareTo(TOUCH_CM.negate()) > 0 && gap.compareTo(SUPPORT_GAP_CM) < 0;
                })
                .filter(q -> overlaps(q, p))
                .toList();
    }

    /** Boxes still on the pallet that p lies or hangs over. They go first: once p is there they cannot get in under it. */
    private static List<Placement> beneath(Placement p, List<Placement> samePallet) {
        return samePallet.stream().filter(q -> q != p && !isOut(q) && overlaps(q, p))
                .filter(q -> q.getPosition().getZ().compareTo(p.getPosition().getZ()) < 0).toList();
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

    /** The pallet each line's robot works on now, or gets next: one per destination, from the oldest job. */
    public List<Execution> currentExecutions() {
        Set<Long> lines = new HashSet<>();
        return executionRepository.findByStatusInOrderByLoadJobConfirmedAtAscIdAsc(List.of(ExecutionStatus.READY, ExecutionStatus.RUNNING))
                .stream().map(Execution::getLoadJob).map(LoadJob::getId).distinct()
                .map(this::current).flatMap(Optional::stream)
                .filter(e -> lines.add(e.getLoadJob().getDestination().getId())).toList();
    }
}
