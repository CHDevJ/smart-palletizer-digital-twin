package com.example.demo.metrics;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.Plan;
import com.example.demo.domain.RemeasureReason;
import com.example.demo.domain.SizeCm;
import com.example.demo.domain.StepResult;
import com.example.demo.execution.LoadResult;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * Numbers for the 관제 metric cards (DT-40, Confluence 「프론트 화면 구성(초안)」 section 3).
 * shortcut: computed from all rows on every call; fine for the demo (tens of boxes), add SQL aggregates for the
 * 9,600-box set.
 */
@Service
@RequiredArgsConstructor
public class MetricsService {

    /** SIZE_MISMATCH limit in judgement-rules.md (temporary, DT-26). */
    static final double TOLERANCE_CM = 1.0;

    /** @param rejectRatePct rejected ÷ measured; null before the first measurement */
    public record BoxMetrics(long measured, long rejected, long remeasured, Double rejectRatePct,
                             Double remeasureRatePct, Map<RemeasureReason, Long> rejectedByReason) {
    }

    /** Largest of |measured − declared| over w, d, h per box, in real cm (the 2x real boxes are halved back). */
    public record SizeDiffMetrics(long boxes, Double averageCm, Double maxCm, long overTolerance, double toleranceCm) {
    }

    /** @param averageFillRatePct of the confirmed plans; averageActualFillRatePct of the finished pallets, same formula */
    public record LoadingMetrics(long palletsCompleted, long boxesPlaced, Double averagePalletSec,
                                 Double averageSecPerBox, Double averageFillRatePct, Double averageActualFillRatePct,
                                 long plannedPallets) {
    }

    public record Metrics(Long destinationId, BoxMetrics boxes, SizeDiffMetrics sizeDiff, LoadingMetrics loading) {
    }

    private final BoxRepository boxRepository;
    private final ExecutionRepository executionRepository;
    private final LoadJobRepository loadJobRepository;

    /** @param destinationId null for all destinations (QR-unreadable rejects have none and count only then) */
    @Transactional(readOnly = true)
    public Metrics metrics(Long destinationId) {
        List<Box> boxes = boxRepository.findAll().stream()
                .filter(b -> destinationId == null
                        || (b.getDestination() != null && destinationId.equals(b.getDestination().getId())))
                .toList();
        return new Metrics(destinationId, boxMetrics(boxes), sizeDiff(boxes), loading(destinationId));
    }

    private static BoxMetrics boxMetrics(List<Box> boxes) {
        // a matched QR-unreadable reject is the same box as the planned one excluded for it
        List<Box> measured = boxes.stream()
                .filter(b -> b.getStatus() != BoxStatus.EXPECTED && b.getMatchedBox() == null).toList();
        Map<RemeasureReason, Long> byReason = new EnumMap<>(RemeasureReason.class);
        long rejected = 0;
        for (Box b : measured) {
            if (b.getStatus() == BoxStatus.REJECTED) {
                rejected++;
                if (b.getReason() != null) {
                    byReason.merge(b.getReason(), 1L, Long::sum);
                }
            }
        }
        long remeasured = measured.stream().filter(b -> b.getRemeasureCount() > 0).count();
        return new BoxMetrics(measured.size(), rejected, remeasured, pct(rejected, measured.size()),
                pct(remeasured, measured.size()), byReason);
    }

    /** Boxes whose measurement was accepted (in the buffer, placed or failed by the robot). */
    private static SizeDiffMetrics sizeDiff(List<Box> boxes) {
        List<Double> diffs = boxes.stream()
                .filter(b -> b.getStatus() == BoxStatus.BUFFERED || b.getStatus() == BoxStatus.PLACED
                        || b.getStatus() == BoxStatus.FAILED)
                .filter(b -> b.getMeasured() != null && b.getNominal() != null)
                .map(MetricsService::largestDiff)
                .toList();
        if (diffs.isEmpty()) {
            return new SizeDiffMetrics(0, null, null, 0, TOLERANCE_CM);
        }
        return new SizeDiffMetrics(diffs.size(), round(diffs.stream().mapToDouble(d -> d).average().orElse(0)),
                round(diffs.stream().mapToDouble(d -> d).max().orElse(0)),
                diffs.stream().filter(d -> d > TOLERANCE_CM + 1e-9).count(), TOLERANCE_CM);
    }

    /** Horizontal sides compared long with long, short with short: vision and QR may name them the other way. */
    static double largestDiff(Box b) {
        SizeCm m = b.getMeasured(), n = b.getNominal();
        double scale = b.getTrackingNo() != null && b.getTrackingNo().startsWith("9000") ? 0.5 : 1.0;
        double longDiff = Math.abs(max(m) - max(n));
        double shortDiff = Math.abs(min(m) - min(n));
        double heightDiff = Math.abs(m.getH().doubleValue() - n.getH().doubleValue());
        return Math.max(longDiff, Math.max(shortDiff, heightDiff)) * scale;
    }

    private LoadingMetrics loading(Long destinationId) {
        List<LoadJob> jobs = loadJobRepository.findAll().stream()
                .filter(j -> destinationId == null || destinationId.equals(j.getDestination().getId()))
                .toList();
        List<Execution> completed = jobs.stream()
                .flatMap(j -> executionRepository.findByLoadJobIdOrderByPalletSeqAsc(j.getId()).stream())
                .filter(e -> e.getStatus() == ExecutionStatus.COMPLETED && e.getStartedAt() != null
                        && e.getCompletedAt() != null)
                .toList();
        long placed = completed.stream()
                .mapToLong(e -> e.getSteps().stream().filter(s -> s.getResult() == StepResult.PLACED).count()).sum();
        double seconds = completed.stream()
                .mapToDouble(e -> Duration.between(e.getStartedAt(), e.getCompletedAt()).toMillis() / 1000.0).sum();
        OptionalDouble actualFill = completed.stream()
                .filter(e -> e.getLoadJob().getStatus() != LoadJobStatus.CANCELLED) // as for the plans below
                .map(LoadResult::fillRatePct).filter(Objects::nonNull).mapToDouble(f -> f).average();
        List<Plan> confirmed = jobs.stream()
                .filter(j -> j.getStatus() != LoadJobStatus.CANCELLED)
                .map(LoadJob::getConfirmedPlan).filter(Objects::nonNull).toList();
        return new LoadingMetrics(completed.size(), placed,
                completed.isEmpty() ? null : round(seconds / completed.size()),
                placed == 0 ? null : round(seconds / placed),
                confirmed.isEmpty() ? null : round(confirmed.stream().mapToDouble(p -> p.getFillRatePct().doubleValue())
                        .average().orElse(0)),
                actualFill.isPresent() ? round(actualFill.getAsDouble()) : null,
                confirmed.stream().mapToLong(Plan::getPalletCount).sum());
    }

    private static double max(SizeCm s) {
        return Math.max(s.getW().doubleValue(), s.getD().doubleValue());
    }

    private static double min(SizeCm s) {
        return Math.min(s.getW().doubleValue(), s.getD().doubleValue());
    }

    private static Double pct(long part, long whole) {
        return whole == 0 ? null : round(100.0 * part / whole);
    }

    private static double round(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
