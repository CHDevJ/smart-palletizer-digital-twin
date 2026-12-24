package com.example.demo.execution;

import com.example.demo.domain.Box;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.StepResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The confirmed plan's figures next to those of the boxes really on the pallets (measured sizes, final spots).
 * Same formulas on both sides: packer.py metrics() per pallet, then mean fill, lowest stability and highest stack
 * like PlanMapper.toPlan, so the two can be compared.
 *
 * @param actual null until the first box is placed
 */
public record LoadResult(Long loadJobId, Figures planned, Figures actual, List<PalletResult> pallets) {

    /** @param fillRatePct boxes ÷ (pallet area × the pallet's own stack height), as in the plan */
    public record Figures(int palletCount, double fillRatePct, int stabilityScore, double stackHeightCm) {
    }

    public record PalletResult(String palletId, double fillRatePct, int stabilityScore, double stackHeightCm) {
    }

    static LoadResult of(Plan plan, List<Execution> executions) {
        // as planned: palletCount grows with the pallets added while loading (DT-75)
        int plannedPallets = plan.getPlacements().stream().mapToInt(Placement::plannedPalletSeq).max().orElse(0);
        List<PalletResult> pallets = executions.stream().map(LoadResult::pallet).filter(Objects::nonNull).toList();
        return new LoadResult(plan.getLoadJob().getId(),
                new Figures(plannedPallets, plan.getFillRatePct().doubleValue(), plan.getStabilityScore(),
                        plan.getStackHeightCm().doubleValue()),
                pallets.isEmpty() ? null : new Figures(pallets.size(),
                        round(pallets.stream().mapToDouble(PalletResult::fillRatePct).average().orElse(0), 2),
                        pallets.stream().mapToInt(PalletResult::stabilityScore).min().orElse(0),
                        pallets.stream().mapToDouble(PalletResult::stackHeightCm).max().orElse(0)),
                pallets);
    }

    private static PalletResult pallet(Execution e) {
        Set<Integer> placedSeqs = e.getSteps().stream().filter(s -> s.getResult() == StepResult.PLACED)
                .map(ExecutionStep::getSeq).collect(Collectors.toSet());
        List<Placement> placed = e.placements().stream().filter(p -> placedSeqs.contains(p.getSeq())).toList();
        if (placed.isEmpty()) {
            return null;
        }
        PalletType pallet = e.getLoadJob().getPalletType();
        double length = pallet.getLengthCm().doubleValue(), width = pallet.getWidthCm().doubleValue();
        double height = 0, volume = 0, weight = 0, momentX = 0, momentY = 0, support = 1;
        for (Placement p : placed) {
            double x = p.getPosition().getX().doubleValue(), y = p.getPosition().getY().doubleValue();
            double z = p.getPosition().getZ().doubleValue(), h = p.getSize().getZ().doubleValue();
            double v = p.getSize().getX().doubleValue() * p.getSize().getY().doubleValue() * h;
            double kg = weightKg(p.getBox(), v);
            height = Math.max(height, z + h);
            volume += v;
            weight += kg;
            momentX += kg * x;
            momentY += kg * y;
            if (z > 0) {
                support = Math.min(support, LoadingDispatcher.supportRatio(p, LoadingDispatcher.supporters(p, placed)));
            }
        }
        double offset = weight <= 0 ? 0 : Math.hypot(momentX / weight - length / 2, momentY / weight - width / 2)
                / (Math.hypot(length, width) / 2);
        return new PalletResult(e.getPalletId(), round(100 * volume / (length * width * height), 2),
                (int) Math.round(100 * (0.6 * support + 0.4 * Math.max(0, 1 - 2 * offset))), round(height, 1));
    }

    /** Unknown weight: 1 kg per 1000 cm³ (decisions.md #19). */
    private static double weightKg(Box box, double volume) {
        BigDecimal kg = box.getShipment() == null ? null : box.getShipment().getWeightKg();
        return kg == null ? volume / 1000 : kg.doubleValue();
    }

    private static double round(double v, int digits) {
        return BigDecimal.valueOf(v).setScale(digits, RoundingMode.HALF_UP).doubleValue();
    }
}
