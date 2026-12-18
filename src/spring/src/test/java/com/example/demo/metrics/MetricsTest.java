package com.example.demo.metrics;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.domain.Destination;
import com.example.demo.plan.PlanFlowTest;
import com.example.demo.repository.DestinationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

/** GET /metrics on its own destination M1: reject and remeasure rates, size difference (real box halved back). */
@SpringBootTest
@AutoConfigureMockMvc
class MetricsTest {

    @Autowired MockMvcTester mvc;
    @Autowired DestinationRepository destinationRepository;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void cardsCountTheMeasuredBoxesOfOneDestination() {
        Destination m1 = destinationRepository.save(new Destination("M1", "test M1", 10,
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        assertThat(PlanFlowTest.registerShipments(mvc, "M1", "7401", 4)).hasStatus(201); // 30x20x10
        assertThat(post("/api/v1/shipments", """
                {"items":[{"trackingNo":"900000000077","destinationCode":"M1","nominalCm":{"w":12,"d":8.8,"h":6.2}}]}"""))
                .hasStatus(201);

        measure("740100000001", "{\"w\":30.4,\"d\":20,\"h\":10}", "OK", "null");                // diff 0.4
        measure("740100000002", "{\"w\":34,\"d\":20,\"h\":10}", "REMEASURE", "\"SIZE_MISMATCH\"");
        measure("740100000002", "{\"w\":20,\"d\":31.5,\"h\":10}", "OK", "null");                // sides swapped, diff 1.5
        measure("740100000003", "null", "REJECT", "\"MEASURE_FAILED\"");
        // 740100000004 never arrives (EXPECTED)
        assertThat(post("/api/v1/boxes/measurements", """
                {"trackingNo":"900000000077","destinationCode":"M1","nominalCm":{"w":12,"d":8.8,"h":6.2},
                 "measuredCm":{"w":12.3,"d":8.8,"h":6.2},"status":"OK","measuredAt":"2026-12-18T10:00:00+09:00"}"""))
                .hasStatus(201);                                                                // real diff 0.3

        MvcTestResult metrics = mvc.get().uri("/api/v1/metrics?destinationId={id}", m1.getId()).exchange();
        assertThat(metrics).hasStatusOk();
        assertThat(metrics).bodyJson().extractingPath("$.boxes.measured").isEqualTo(4);
        assertThat(metrics).bodyJson().extractingPath("$.boxes.rejected").isEqualTo(1);
        assertThat(metrics).bodyJson().extractingPath("$.boxes.remeasured").isEqualTo(1);
        assertThat(metrics).bodyJson().extractingPath("$.boxes.rejectRatePct").isEqualTo(25.0);
        assertThat(metrics).bodyJson().extractingPath("$.boxes.remeasureRatePct").isEqualTo(25.0);
        assertThat(metrics).bodyJson().extractingPath("$.boxes.rejectedByReason.MEASURE_FAILED").isEqualTo(1);
        assertThat(metrics).bodyJson().extractingPath("$.sizeDiff.boxes").isEqualTo(3);
        assertThat(metrics).bodyJson().extractingPath("$.sizeDiff.averageCm").isEqualTo(0.73);
        assertThat(metrics).bodyJson().extractingPath("$.sizeDiff.maxCm").isEqualTo(1.5);
        assertThat(metrics).bodyJson().extractingPath("$.sizeDiff.overTolerance").isEqualTo(1);
        assertThat(metrics).bodyJson().extractingPath("$.loading.palletsCompleted").isEqualTo(0);
        assertThat(metrics).bodyJson().extractingPath("$.loading.averagePalletSec").isNull();
    }

    private void measure(String trackingNo, String measured, String status, String reason) {
        assertThat(post("/api/v1/boxes/measurements", """
                {"trackingNo":"%s","destinationCode":"M1","nominalCm":{"w":30,"d":20,"h":10},"measuredCm":%s,
                 "status":"%s","reason":%s,"measuredAt":"2026-12-18T10:00:00+09:00"}"""
                .formatted(trackingNo, measured, status, reason)).getResponse().getStatus()).isBetween(200, 201);
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
