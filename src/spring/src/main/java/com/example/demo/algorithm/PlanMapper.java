package com.example.demo.algorithm;

import com.example.demo.algorithm.AlgorithmDtos.BoxIn;
import com.example.demo.algorithm.AlgorithmDtos.Pallet;
import com.example.demo.algorithm.AlgorithmDtos.PlanRequest;
import com.example.demo.domain.Box;
import com.example.demo.domain.Handling;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.SizeCm;
import com.example.demo.domain.Strategy;
import com.example.demo.domain.Vec3Cm;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Converts between the algorithm server format and the domain (openapi-algorithm.yaml conversion table):
 * corner (x, y, z) + (w, l, h) -> bottom-center position, rot 0/1 -> yaw 0/90, fill 0~1 -> percent.
 */
public final class PlanMapper {

    /** decisions.md #19: weight unknown -> 1kg per 1000cm³. */
    private static final double KG_PER_CM3_DEFAULT = 1.0 / 1000.0;

    private PlanMapper() {
    }

    public static PlanRequest toRequest(LoadJob job, List<Box> boxes) {
        PalletType pallet = job.getPalletType();
        List<BoxIn> boxIns = boxes.stream()
                .map(PlanMapper::toBoxIn)
                .toList();
        List<String> modes = Arrays.stream(Strategy.values()).map(Strategy::algorithmMode).toList();
        return new PlanRequest(job.getId(),
                new Pallet(pallet.getLengthCm(), pallet.getWidthCm(), pallet.getMaxStackHeightCm()),
                boxIns, modes);
    }

    public static BoxIn toBoxIn(Box box) {
        SizeCm size = box.getMeasured() != null ? box.getMeasured() : box.getNominal();
        BigDecimal weight = box.getShipment() == null ? null : box.getShipment().getWeightKg();
        List<String> handling = box.getShipment() == null ? List.of()
                : box.getShipment().getHandling().stream().map(Handling::name).sorted().toList();
        return new BoxIn(box.getId(), size.getW(), size.getD(), size.getH(), weight, handling);
    }

    /**
     * Builds a domain plan from the algorithm plans of its pallets, in pallet order (same mode).
     * Metrics: fill is the pallet average, stability the worst pallet, height the tallest pallet,
     * center of gravity is pallet 1's.
     *
     * @throws AlgorithmException if a placement refers to a box that is not in the job
     */
    public static Plan toPlan(LoadJob job, List<Box> boxes, List<AlgorithmDtos.Plan> pallets) {
        Map<Long, Box> boxById = boxes.stream().collect(Collectors.toMap(Box::getId, Function.identity()));
        List<AlgorithmDtos.Plan> used = pallets.stream()
                .filter(p -> p.placements() != null && !p.placements().isEmpty()).toList();
        AlgorithmDtos.Plan last = pallets.get(pallets.size() - 1);
        List<AlgorithmDtos.Placement> first = used.isEmpty() ? List.of() : used.get(0).placements();

        int layerCount = 0;
        for (AlgorithmDtos.Plan p : used) {
            layerCount = Math.max(layerCount, layerLevels(p.placements()).size());
        }
        Plan plan = Plan.builder()
                .loadJob(job)
                .strategy(Strategy.fromAlgorithmMode(pallets.get(0).mode()))
                .placedCount(used.stream().mapToInt(p -> p.placements().size()).sum())
                .unplacedBoxIds(last.unplacedBoxIds()) // what even the next pallet could not take
                .fillRatePct(BigDecimal.valueOf(used.stream().mapToDouble(p -> p.metrics().fill()).average().orElse(0) * 100)
                        .setScale(2, RoundingMode.HALF_UP))
                .stabilityScore(used.stream().mapToInt(p -> p.metrics().stabilityScore()).min().orElse(0))
                .stackHeightCm(cm(used.stream().mapToDouble(p -> p.metrics().height()).max().orElse(0)))
                .layerCount(used.isEmpty() ? null : layerCount)
                .centerOfGravity(centerOfGravity(first, boxById))
                .palletCount(used.size())
                .build();

        int seq = 0;
        for (int i = 0; i < used.size(); i++) {
            List<AlgorithmDtos.Placement> placements = used.get(i).placements().stream()
                    .sorted(Comparator.comparingInt(AlgorithmDtos.Placement::order)).toList();
            TreeSet<BigDecimal> levels = layerLevels(placements);
            for (AlgorithmDtos.Placement p : placements) {
                Box box = boxById.get(p.boxId());
                if (box == null) {
                    throw new AlgorithmException("ALGORITHM_BAD_RESPONSE",
                            "적재안에 작업에 없는 상자가 있습니다: " + p.boxId());
                }
                plan.addPlacement(new Placement(
                        ++seq,
                        i + 1,
                        box,
                        new Vec3Cm(cm(p.w()), cm(p.l()), cm(p.h())),
                        new Vec3Cm(cm(p.x() + p.w() / 2), cm(p.y() + p.l() / 2), cm(p.z())),
                        p.rot() == 1 ? 90 : 0,
                        levels.headSet(cm(p.z()), true).size()));
            }
        }
        return plan;
    }

    private static TreeSet<BigDecimal> layerLevels(List<AlgorithmDtos.Placement> placements) {
        return placements.stream().map(p -> cm(p.z())).collect(Collectors.toCollection(TreeSet::new));
    }

    /** Weighted center of all placed boxes (box centers). */
    private static Vec3Cm centerOfGravity(List<AlgorithmDtos.Placement> placements, Map<Long, Box> boxById) {
        double total = 0, sx = 0, sy = 0, sz = 0;
        for (AlgorithmDtos.Placement p : placements) {
            double weight = weightOf(boxById.get(p.boxId()), p);
            total += weight;
            sx += weight * (p.x() + p.w() / 2);
            sy += weight * (p.y() + p.l() / 2);
            sz += weight * (p.z() + p.h() / 2);
        }
        if (total <= 0) return null;
        return new Vec3Cm(cm(sx / total), cm(sy / total), cm(sz / total));
    }

    private static double weightOf(Box box, AlgorithmDtos.Placement p) {
        if (box != null && box.getShipment() != null && box.getShipment().getWeightKg() != null) {
            return box.getShipment().getWeightKg().doubleValue();
        }
        return p.w() * p.l() * p.h() * KG_PER_CM3_DEFAULT;
    }

    /** A placement as an obstacle for a re-plan: bottom center back to the left-front-bottom corner. */
    public static AlgorithmDtos.FixedBox toFixed(Placement p) {
        BigDecimal two = BigDecimal.valueOf(2);
        Vec3Cm size = p.getSize(), pos = p.getPosition();
        return new AlgorithmDtos.FixedBox(p.getBox().getId(),
                pos.getX().subtract(size.getX().divide(two)), pos.getY().subtract(size.getY().divide(two)), pos.getZ(),
                size.getX(), size.getY(), size.getZ());
    }

    /** Moves a placement to the spot the algorithm found for it (same conversion as {@link #toPlan}). */
    public static void moveTo(Placement target, AlgorithmDtos.Placement p) {
        target.moveTo(new Vec3Cm(cm(p.w()), cm(p.l()), cm(p.h())),
                new Vec3Cm(cm(p.x() + p.w() / 2), cm(p.y() + p.l() / 2), cm(p.z())),
                p.rot() == 1 ? 90 : 0);
    }

    /** cm, one decimal place. */
    static BigDecimal cm(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP);
    }
}
