package com.example.demo.comparison;

import com.example.demo.algorithm.AlgorithmDtos;
import com.example.demo.algorithm.AlgorithmException;
import com.example.demo.algorithm.PlanMapper;
import com.example.demo.common.ApiException;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.plan.PlanningWorker;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.LoadJobRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * as-is / to-be (DT-41, 「프론트 화면 구성(초안)」 4번 "가. 실측 없이"): what goes wrong when the plan made from the
 * declared (QR) sizes meets the measured boxes, against planning the same boxes from their measured sizes.
 */
@Service
@RequiredArgsConstructor
public class ComparisonService {

    private static final double EPS = 0.05;

    /** Planned from declared sizes, then the measured boxes put at the planned spots. */
    public record AsIs(int palletCount, double fillRatePct, double stackHeightCm, int problemBoxes, int overlapping,
                       int outOfPallet, int overHeight, List<Long> problemBoxIds) {
    }

    /** The same boxes planned from their measured sizes, same mode. */
    public record ToBe(int palletCount, int placedCount, int unplacedCount, double fillRatePct, double stackHeightCm) {
    }

    public record Comparison(Long loadJobId, String strategy, int boxes, AsIs asIs, ToBe toBe) {
    }

    /** Everything read from the database, so the algorithm runs without a transaction. */
    private record Input(LoadJob job, List<Box> boxes, String strategy, boolean finished, AsIs asIs,
                         AlgorithmDtos.PlanRequest measured) {
    }

    private record Spot(Placement placement, double x0, double x1, double y0, double y1, double z0, double h) {
        double top() {
            return z0 + h;
        }
    }

    /**
     * Results of completed load jobs, whose boxes no longer change (DT-72): to-be calls the algorithm for a minute or two.
     * shortcut: kept in memory, so the first request after a restart computes it again; store it if that matters.
     */
    private final Map<Long, Comparison> completed = new ConcurrentHashMap<>();
    /** Being computed now, by what the algorithm is asked: the same boxes and sizes wait for the same result (DT-78). */
    private final Map<AlgorithmDtos.PlanRequest, CompletableFuture<Comparison>> running = new ConcurrentHashMap<>();
    private final LoadJobRepository loadJobRepository;
    private final BoxRepository boxRepository;
    private final PlanningWorker planningWorker;
    private final TransactionTemplate tx;

    /** Calls the algorithm server, so it takes a minute or two; no database connection is held meanwhile. */
    public Comparison compare(long loadJobId) {
        Comparison cached = completed.get(loadJobId);
        if (cached != null) {
            return cached;
        }
        Input in = tx.execute(status -> read(loadJobId));
        CompletableFuture<Comparison> mine = new CompletableFuture<>();
        CompletableFuture<Comparison> first = running.putIfAbsent(in.measured(), mine);
        if (first != null) {
            return keep(in, await(first));
        }
        try {
            cached = completed.get(loadJobId); // the one before may have finished while this read the boxes
            Comparison result = cached != null ? cached : keep(in,
                    new Comparison(loadJobId, in.strategy(), in.boxes().size(), in.asIs(), toBe(in)));
            mine.complete(result);
            return result;
        } catch (Throwable e) {
            mine.completeExceptionally(e); // those waiting get the same error; the next request tries again
            throw e;
        } finally {
            running.remove(in.measured());
        }
    }

    private Comparison keep(Input in, Comparison result) {
        if (in.finished()) {
            completed.put(result.loadJobId(), result);
        }
        return result;
    }

    private static Comparison await(CompletableFuture<Comparison> first) {
        try {
            return first.join();
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : e;
        }
    }

    private Input read(long loadJobId) {
        LoadJob job = loadJobRepository.findById(loadJobId)
                .orElseThrow(() -> ApiException.notFound("LOAD_JOB_NOT_FOUND", "적재 작업을 찾을 수 없습니다.",
                        Map.of("loadJobId", loadJobId)));
        Plan plan = job.getConfirmedPlan();
        // rejected boxes are on neither side; boxes not measured yet cannot be compared
        List<Box> boxes = boxRepository.findByLoadJobIdOrderByIdAsc(loadJobId).stream()
                .filter(b -> b.getMeasured() != null && b.getStatus() != BoxStatus.REJECTED).toList();
        if (plan == null || boxes.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "COMPARISON_NOT_READY",
                    "확정된 안과 측정된 상자가 있어야 비교할 수 있습니다.", Map.of("loadJobId", loadJobId));
        }
        PalletType pallet = job.getPalletType();
        return new Input(job, boxes, plan.getStrategy().name(), job.getStatus() == LoadJobStatus.COMPLETED,
                asIs(job, plan, boxes), new AlgorithmDtos.PlanRequest(loadJobId,
                new AlgorithmDtos.Pallet(pallet.getLengthCm(), pallet.getWidthCm(), pallet.getMaxStackHeightCm()),
                boxes.stream().map(PlanMapper::toBoxIn).toList(), List.of(plan.getStrategy().algorithmMode())));
    }

    private static AsIs asIs(LoadJob job, Plan plan, List<Box> boxes) {
        PalletType pallet = job.getPalletType();
        double length = pallet.getLengthCm().doubleValue(), width = pallet.getWidthCm().doubleValue();
        double maxHeight = pallet.getMaxStackHeightCm() == null ? Double.MAX_VALUE : pallet.getMaxStackHeightCm().doubleValue();
        Set<Long> compared = new TreeSet<>(boxes.stream().map(Box::getId).toList());
        Set<Long> overlapping = new TreeSet<>(), out = new TreeSet<>(), over = new TreeSet<>();
        double height = 0;
        // as planned: without the boxes carried over and the pallets added while loading (DT-75)
        int pallets = plan.getPlacements().stream().mapToInt(Placement::plannedPalletSeq).max().orElse(0);
        for (int pallet1 = 1; pallet1 <= pallets; pallet1++) {
            int seq = pallet1;
            List<Spot> spots = new ArrayList<>();
            for (Placement p : plan.getPlacements().stream()
                    .filter(p -> p.plannedPalletSeq() == seq)
                    .filter(p -> compared.contains(p.getBox().getId()))
                    .sorted(Comparator.comparing((Placement p) -> p.plannedPosition().getZ()).thenComparing(Placement::getSeq))
                    .toList()) {
                Spot s = measuredAt(p, spots);
                spots.add(s);
                height = Math.max(height, s.top());
                if (s.x0() < -EPS || s.y0() < -EPS || s.x1() > length + EPS || s.y1() > width + EPS) {
                    out.add(p.getBox().getId());
                }
                if (s.top() > maxHeight + EPS) {
                    over.add(p.getBox().getId());
                }
            }
            for (int i = 0; i < spots.size(); i++) {
                for (int j = i + 1; j < spots.size(); j++) {
                    Spot a = spots.get(i), b = spots.get(j);
                    if (overlap(a.x0(), a.x1(), b.x0(), b.x1()) > EPS && overlap(a.y0(), a.y1(), b.y0(), b.y1()) > EPS
                            && overlap(a.z0(), a.top(), b.z0(), b.top()) > EPS) {
                        overlapping.add(a.placement().getBox().getId());
                        overlapping.add(b.placement().getBox().getId());
                    }
                }
            }
        }
        Set<Long> problems = new TreeSet<>(overlapping);
        problems.addAll(out);
        problems.addAll(over);
        return new AsIs(pallets, plan.getFillRatePct().doubleValue(), round(height), problems.size(),
                overlapping.size(), out.size(), over.size(), List.copyOf(problems));
    }

    /**
     * The measured box centered on its planned spot, turned like the plan (long side along the planned long side),
     * resting on the measured tops of the boxes planned below it.
     */
    private static Spot measuredAt(Placement p, List<Spot> below) {
        var m = p.getBox().getMeasured();
        double longSide = Math.max(m.getW().doubleValue(), m.getD().doubleValue());
        double shortSide = Math.min(m.getW().doubleValue(), m.getD().doubleValue());
        boolean longAlongX = p.plannedSize().getX().compareTo(p.plannedSize().getY()) >= 0;
        double sx = longAlongX ? longSide : shortSide, sy = longAlongX ? shortSide : longSide;
        double cx = p.plannedPosition().getX().doubleValue(), cy = p.plannedPosition().getY().doubleValue();
        double x0 = cx - sx / 2, x1 = cx + sx / 2, y0 = cy - sy / 2, y1 = cy + sy / 2;
        double plannedZ = p.plannedPosition().getZ().doubleValue();
        double z0 = below.stream()
                .filter(s -> s.placement().plannedPosition().getZ().doubleValue() < plannedZ - EPS)
                .filter(s -> overlap(x0, x1, s.x0(), s.x1()) > EPS && overlap(y0, y1, s.y0(), s.y1()) > EPS)
                .mapToDouble(Spot::top).max().orElse(0);
        return new Spot(p, x0, x1, y0, y1, z0, m.getH().doubleValue());
    }

    private ToBe toBe(Input in) {
        try {
            Plan measured = PlanMapper.toPlan(in.job(), in.boxes(),
                    planningWorker.planAllPallets(in.measured()).get(0));
            return new ToBe(measured.getPalletCount(), measured.getPlacedCount(), measured.getUnplacedBoxIds().size(),
                    measured.getFillRatePct().doubleValue(), measured.getStackHeightCm().doubleValue());
        } catch (AlgorithmException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, e.getCode(), "알고리즘 서버로 실측 계획을 만들지 못했습니다.",
                    Map.of("loadJobId", in.measured().loadJobId()));
        }
    }

    private static double overlap(double a0, double a1, double b0, double b1) {
        return Math.min(a1, b1) - Math.max(a0, b0);
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
