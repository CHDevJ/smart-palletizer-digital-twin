package com.example.demo.repository;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.ExecutionStep;
import com.example.demo.domain.Handling;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobCreatedBy;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Placement;
import com.example.demo.domain.Plan;
import com.example.demo.domain.RemeasureReason;
import com.example.demo.domain.Shipment;
import com.example.demo.domain.SizeCm;
import com.example.demo.domain.StepResult;
import com.example.demo.domain.Strategy;
import com.example.demo.domain.Vec3Cm;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class DomainRepositoryTest {

    @Autowired EntityManager em;
    @Autowired PalletTypeRepository palletTypeRepository;
    @Autowired DestinationRepository destinationRepository;
    @Autowired ShipmentRepository shipmentRepository;
    @Autowired BoxRepository boxRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @Autowired PlanRepository planRepository;
    @Autowired ExecutionRepository executionRepository;

    Destination destA;

    @BeforeEach
    void setUp() {
        PalletType pallet = palletTypeRepository.save(new PalletType("110x110 표준",
                bd("110.0"), bd("110.0"), bd("15.0"), bd("135.0")));
        destA = destinationRepository.save(new Destination("A", "도착지 A", 10, pallet));
    }

    @Test
    void sizesKeepOneDecimalPlace() {
        shipmentRepository.save(new Shipment("202612150007", destA, size("42.1", "27.9", "16.1"),
                bd("3.2"), Set.of(Handling.FRAGILE), "의류"));
        em.flush();
        em.clear();

        Shipment found = shipmentRepository.findById("202612150007").orElseThrow();
        assertThat(found.getNominal().getW()).isEqualByComparingTo("42.1");
        assertThat(found.getNominal().getD()).isEqualByComparingTo("27.9");
        assertThat(found.getHandling()).containsExactly(Handling.FRAGILE);
        assertThat(found.getDestination().getCode()).isEqualTo("A");
    }

    @Test
    void okBoxIsBufferedAndRemeasureIsNot() {
        Shipment shipment = shipmentRepository.save(new Shipment("202612150001", destA,
                size("40.0", "30.0", "20.0"), bd("2.0"), Set.of(), null));
        Box ok = boxRepository.save(new Box(shipment, destA, MeasurementStatus.OK, null,
                size("40.0", "30.0", "20.0"), size("40.2", "29.9", "20.1"), OffsetDateTime.now()));
        Box remeasure = boxRepository.save(new Box(null, destA, MeasurementStatus.REMEASURE,
                RemeasureReason.QR_UNREADABLE, size("40.0", "30.0", "20.0"), null, OffsetDateTime.now()));
        em.flush();
        em.clear();

        assertThat(boxRepository.countByDestinationIdAndStatus(destA.getId(), BoxStatus.BUFFERED)).isEqualTo(1);
        Box foundOk = boxRepository.findById(ok.getId()).orElseThrow();
        assertThat(foundOk.getTrackingNo()).isEqualTo("202612150001");
        assertThat(foundOk.getMeasured().getW()).isEqualByComparingTo("40.2");
        Box foundRemeasure = boxRepository.findById(remeasure.getId()).orElseThrow();
        assertThat(foundRemeasure.getStatus()).isEqualTo(BoxStatus.REMEASURE_WAITING);
        assertThat(foundRemeasure.getTrackingNo()).isNull();
        assertThat(foundRemeasure.getMeasured()).isNull();
    }

    @Test
    void loadJobPlanAndExecutionRoundTrip() {
        Box box = boxRepository.save(new Box(null, destA, MeasurementStatus.OK, null,
                size("40.0", "30.0", "20.0"), size("40.0", "30.0", "20.0"), OffsetDateTime.now()));
        LoadJob job = loadJobRepository.save(new LoadJob(destA, LoadJobCreatedBy.AUTO));
        box.assignTo(job);

        Plan plan = Plan.builder()
                .loadJob(job).strategy(Strategy.A).placedCount(1).unplacedBoxIds(List.of())
                .fillRatePct(bd("75.00")).stabilityScore(83).stackHeightCm(bd("20.0"))
                .centerOfGravity(vec("20.0", "15.0", "10.0")).palletCount(1)
                .build();
        plan.addPlacement(new Placement(1, 1, box, vec("40.0", "30.0", "20.0"), vec("20.0", "15.0", "0.0"), 0, 1));
        planRepository.save(plan);
        job.confirm(plan);

        Execution execution = new Execution(job, plan, 1, java.time.LocalDate.of(2026, 12, 18), 0);
        execution.addStep(ExecutionStep.builder().seq(1).box(box).result(StepResult.PLACED)
                .actualPosition(vec("20.1", "15.0", "0.0")).actualYawDeg(0).positionErrorCm(bd("0.1")).build());
        executionRepository.save(execution);
        em.flush();
        em.clear();

        LoadJob foundJob = loadJobRepository.findById(job.getId()).orElseThrow();
        assertThat(foundJob.getStatus()).isEqualTo(LoadJobStatus.CONFIRMED);
        assertThat(foundJob.getPalletType().getMaxStackHeightCm()).isEqualByComparingTo("135.0");
        assertThat(foundJob.getBoxes()).hasSize(1);
        assertThat(foundJob.getConfirmedPlan().getId()).isEqualTo(plan.getId());

        Plan foundPlan = planRepository.findByLoadJobIdOrderByStrategyAsc(job.getId()).get(0);
        assertThat(foundPlan.getPlacements()).hasSize(1);
        assertThat(foundPlan.getPlacements().get(0).getPosition().getX()).isEqualByComparingTo("20.0");

        Execution foundExec = executionRepository.findByLoadJobIdOrderByPalletSeqAsc(job.getId()).get(0);
        assertThat(foundExec.getStatus()).isEqualTo(ExecutionStatus.READY);
        assertThat(foundExec.getPalletId()).isEqualTo("PLT-20261218-" + destA.getCode() + "-01");
        assertThat(foundExec.getSteps()).extracting(ExecutionStep::getResult).containsExactly(StepResult.PLACED);
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static SizeCm size(String w, String d, String h) {
        return new SizeCm(bd(w), bd(d), bd(h));
    }

    private static Vec3Cm vec(String x, String y, String z) {
        return new Vec3Cm(bd(x), bd(y), bd(z));
    }
}
