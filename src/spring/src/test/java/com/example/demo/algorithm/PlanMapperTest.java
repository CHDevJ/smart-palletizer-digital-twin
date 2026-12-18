package com.example.demo.algorithm;

import com.example.demo.algorithm.AlgorithmDtos.Metrics;
import com.example.demo.algorithm.AlgorithmDtos.PlanRequest;
import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Handling;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.Shipment;
import com.example.demo.domain.SizeCm;
import com.example.demo.domain.Strategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlanMapperTest {

    LoadJob job;
    Box box1015;
    Box box1018;

    @BeforeEach
    void setUp() {
        PalletType pallet = new PalletType("110x110", bd("110.0"), bd("110.0"), bd("15.0"), bd("135.0"));
        Destination dest = new Destination("A", "도착지 A", 10, pallet);
        job = new LoadJob(dest, LoadJobCreatedBy.AUTO);
        ReflectionTestUtils.setField(job, "id", 42L);

        Shipment s1 = new Shipment("202612150001", dest, size("40.0", "30.0", "25.0"), bd("4.0"), Set.of(), null);
        Shipment s2 = new Shipment("202612150002", dest, size("60.0", "40.0", "30.0"), bd("8.5"),
                Set.of(Handling.NO_TIP), null);
        box1015 = box(1015L, s1, size("40.2", "29.9", "25.0"));
        box1018 = box(1018L, s2, size("60.0", "40.0", "30.0"));
    }

    @Test
    void requestUsesMeasuredSizeAndStackHeightLimit() {
        PlanRequest request = PlanMapper.toRequest(job, List.of(box1015, box1018));

        assertThat(request.loadJobId()).isEqualTo(42L);
        assertThat(request.pallet().maxHeight()).isEqualByComparingTo("135.0");
        assertThat(request.modes()).containsExactly("volume", "balanced", "stable");
        assertThat(request.boxes().get(0).w()).isEqualByComparingTo("40.2");
        assertThat(request.boxes().get(0).l()).isEqualByComparingTo("29.9");
        assertThat(request.boxes().get(1).handling()).containsExactly("NO_TIP");
        assertThat(request.boxes().get(1).weightKg()).isEqualByComparingTo("8.5");
    }

    /** Same numbers as examples/algorithm_plan_response.json and plan_detail_response.json. */
    @Test
    void convertsCornerToBottomCenterAndRotToYaw() {
        var source = new AlgorithmDtos.Plan("stable", List.of(
                new AlgorithmDtos.Placement(1, 1018, 0, 0, 0, 40, 60, 30, 1),
                new AlgorithmDtos.Placement(2, 1015, 40, 0, 0, 40, 30, 25, 0)),
                List.of(), new Metrics(0.28, 30.0, 1.0, 0.06, 95), false);

        Plan plan = PlanMapper.toPlan(job, List.of(box1015, box1018), List.of(source));

        assertThat(plan.getStrategy()).isEqualTo(Strategy.C);
        assertThat(plan.getFillRatePct()).isEqualByComparingTo("28.00");
        assertThat(plan.getStabilityScore()).isEqualTo(95);
        assertThat(plan.getStackHeightCm()).isEqualByComparingTo("30.0");
        assertThat(plan.getLayerCount()).isEqualTo(1);

        Placement first = plan.getPlacements().get(0);
        assertThat(first.getSeq()).isEqualTo(1);
        assertThat(first.getBox()).isSameAs(box1018);
        assertThat(first.getYawDeg()).isEqualTo(90);
        assertThat(first.getPosition().getX()).isEqualByComparingTo("20.0");
        assertThat(first.getPosition().getY()).isEqualByComparingTo("30.0");
        assertThat(first.getPosition().getZ()).isEqualByComparingTo("0.0");
        assertThat(first.getSize().getY()).isEqualByComparingTo("60.0");

        Placement second = plan.getPlacements().get(1);
        assertThat(second.getYawDeg()).isEqualTo(0);
        assertThat(second.getPosition().getX()).isEqualByComparingTo("60.0");
        assertThat(second.getPosition().getY()).isEqualByComparingTo("15.0");

        // weighted center: (8.5*20 + 4*60)/12.5 = 32.8
        assertThat(plan.getCenterOfGravity().getX()).isEqualByComparingTo("32.8");
    }

    @Test
    void layersFollowDistinctHeights() {
        var source = new AlgorithmDtos.Plan("volume", List.of(
                new AlgorithmDtos.Placement(1, 1018, 0, 0, 0, 60, 40, 30, 0),
                new AlgorithmDtos.Placement(2, 1015, 0, 0, 30, 40, 30, 25, 0)),
                List.of(), new Metrics(0.5, 55.0, 1.0, 0.1, 90), true);

        Plan plan = PlanMapper.toPlan(job, List.of(box1015, box1018), List.of(source));

        assertThat(plan.getLayerCount()).isEqualTo(2);
        assertThat(plan.getPlacements()).extracting(Placement::getLayer).containsExactly(1, 2);
        assertThat(plan.getPalletCount()).isEqualTo(1);
    }

    @Test
    void palletsAreNumberedAndSeqRunsAcrossPallets() {
        var pallet1 = new AlgorithmDtos.Plan("volume", List.of(
                new AlgorithmDtos.Placement(1, 1018, 0, 0, 0, 60, 40, 30, 0)),
                List.of(1015L), new Metrics(0.6, 30.0, 1.0, 0.1, 90), true);
        var pallet2 = new AlgorithmDtos.Plan("volume", List.of(
                new AlgorithmDtos.Placement(1, 1015, 0, 0, 0, 40, 30, 25, 0)),
                List.of(), new Metrics(0.2, 25.0, 1.0, 0.1, 70), false);

        Plan plan = PlanMapper.toPlan(job, List.of(box1015, box1018), List.of(pallet1, pallet2));

        assertThat(plan.getPalletCount()).isEqualTo(2);
        assertThat(plan.getPlacedCount()).isEqualTo(2);
        assertThat(plan.getUnplacedBoxIds()).isEmpty();
        assertThat(plan.getFillRatePct()).isEqualByComparingTo("40.00"); // average
        assertThat(plan.getStabilityScore()).isEqualTo(70); // worst pallet
        assertThat(plan.getStackHeightCm()).isEqualByComparingTo("30.0"); // tallest
        assertThat(plan.getPlacements()).extracting(Placement::getSeq).containsExactly(1, 2);
        assertThat(plan.getPlacements()).extracting(Placement::getPalletSeq).containsExactly(1, 2);
    }

    @Test
    void unknownBoxInResponseIsRejected() {
        var source = new AlgorithmDtos.Plan("volume", List.of(
                new AlgorithmDtos.Placement(1, 9999, 0, 0, 0, 10, 10, 10, 0)),
                List.of(), new Metrics(0.1, 10.0, 1.0, 0.1, 90), false);

        assertThatThrownBy(() -> PlanMapper.toPlan(job, List.of(box1015), List.of(source)))
                .isInstanceOf(AlgorithmException.class)
                .hasFieldOrPropertyWithValue("code", "ALGORITHM_BAD_RESPONSE");
    }

    private Box box(long id, Shipment shipment, SizeCm measured) {
        Box box = new Box(shipment, shipment.getDestination(), MeasurementStatus.OK, null,
                shipment.getNominal(), measured, OffsetDateTime.now());
        ReflectionTestUtils.setField(box, "id", id);
        return box;
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static SizeCm size(String w, String d, String h) {
        return new SizeCm(bd(w), bd(d), bd(h));
    }
}
