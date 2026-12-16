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

    private static BoxIn toBoxIn(Box box) {
        SizeCm size = box.getMeasured() != null ? box.getMeasured() : box.getNominal();
        BigDecimal weight = box.getShipment() == null ? null : box.getShipment().getWeightKg();
        List<String> handling = box.getShipment() == null ? List.of()
                : box.getShipment().getHandling().stream().map(Handling::name).sorted().toList();
        return new BoxIn(box.getId(), size.getW(), size.getD(), size.getH(), weight, handling);
    }

    /**
     * Builds a domain plan from one algorithm plan.
     *
     * @throws AlgorithmException if a placement refers to a box that is not in the job
     */
    public static Plan toPlan(LoadJob job, List<Box> boxes, AlgorithmDtos.Plan source) {
        Map<Long, Box> boxById = boxes.stream().collect(Collectors.toMap(Box::getId, Function.identity()));
        List<AlgorithmDtos.Placement> placements = source.placements() == null ? List.of() : source.placements();

        TreeSet<BigDecimal> layerLevels = placements.stream()
                .map(p -> cm(p.z()))
                .collect(Collectors.toCollection(TreeSet::new));

        Plan plan = Plan.builder()
                .loadJob(job)
                .strategy(Strategy.fromAlgorithmMode(source.mode()))
                .placedCount(placements.size())
                .unplacedBoxIds(source.unplacedBoxIds())
                .fillRatePct(BigDecimal.valueOf(source.metrics().fill() * 100).setScale(2, RoundingMode.HALF_UP))
                .stabilityScore(source.metrics().stabilityScore())
                .stackHeightCm(cm(source.metrics().height()))
                .layerCount(placements.isEmpty() ? null : layerLevels.size())
                .centerOfGravity(centerOfGravity(placements, boxById))
                .palletFull(source.palletFull())
                .build();

        for (AlgorithmDtos.Placement p : placements) {
            Box box = boxById.get(p.boxId());
            if (box == null) {
                throw new AlgorithmException("ALGORITHM_BAD_RESPONSE",
                        "적재안에 작업에 없는 상자가 있습니다: " + p.boxId());
            }
            int layer = layerLevels.headSet(cm(p.z()), true).size();
            plan.addPlacement(new Placement(
                    p.order(),
                    box,
                    new Vec3Cm(cm(p.w()), cm(p.l()), cm(p.h())),
                    new Vec3Cm(cm(p.x() + p.w() / 2), cm(p.y() + p.l() / 2), cm(p.z())),
                    p.rot() == 1 ? 90 : 0,
                    layer));
        }
        return plan;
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

    /** cm, one decimal place. */
    static BigDecimal cm(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP);
    }
}
