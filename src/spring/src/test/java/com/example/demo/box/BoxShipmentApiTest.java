package com.example.demo.box;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.algorithm.AlgorithmException;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** QR info -> vision measurements (REMEASURE, overwrite, replay, errors) -> buffer full on destination C. */
@SpringBootTest
@AutoConfigureMockMvc
class BoxShipmentApiTest {

    @Autowired MockMvcTester mvc;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void shipmentsAndMeasurements() throws Exception {
        when(algorithmClient.plan(any())).thenThrow(new AlgorithmException("MODEL_NOT_READY", "test"));

        // QR info
        String shipments = """
                {"items":[
                  {"trackingNo":"999900000001","destinationCode":"C","nominalCm":{"w":42,"d":28,"h":16},
                   "weightKg":3.2,"handling":["FRAGILE"],"contents":"의류"},
                  {"trackingNo":"999900000002","destinationCode":"C","nominalCm":{"w":60,"d":40,"h":30}}]}""";
        assertThat(post("/api/v1/shipments", shipments)).hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.created").isEqualTo(2);
        assertThat(post("/api/v1/shipments", shipments)).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.error.code").isEqualTo("DUPLICATE_TRACKING_NO");
        assertThat(post("/api/v1/shipments", shipments.replace("999900000001", "999900000003")
                .replace("999900000002", "999900000004").replace("\"C\"", "\"Z\"")))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("UNKNOWN_DESTINATION_CODE");
        // every bad row comes back at once, and nothing of the upload is saved
        MvcTestResult bad = post("/api/v1/shipments", """
                {"items":[
                  {"trackingNo":"999900000001","destinationCode":"C","nominalCm":{"w":42,"d":28,"h":16}},
                  {"trackingNo":"999900000005","destinationCode":"C","nominalCm":{"w":42,"d":28,"h":16}},
                  {"trackingNo":"999900000006","destinationCode":"Z","nominalCm":{"w":0,"d":28,"h":16}}]}""");
        assertThat(bad).hasStatus(HttpStatus.CONFLICT);
        assertThat(bad).bodyJson().extractingPath("$.error.code").isEqualTo("DUPLICATE_TRACKING_NO");
        assertThat(bad).bodyJson().extractingPath("$.error.details.errors.length()").isEqualTo(3);
        assertThat(bad).bodyJson().extractingPath("$.error.details.errors[1].index").isEqualTo(2);
        assertThat(bad).bodyJson().extractingPath("$.error.details.errors[1].code").isEqualTo("VALIDATION_ERROR");
        assertThat(bad).bodyJson().extractingPath("$.error.details.errors[2].code").isEqualTo("UNKNOWN_DESTINATION_CODE");
        assertThat(mvc.get().uri("/api/v1/shipments/999900000005").exchange()).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri("/api/v1/shipments/999900000003").exchange()).hasStatus(HttpStatus.NOT_FOUND);
        MvcTestResult one = mvc.get().uri("/api/v1/shipments/999900000001").exchange();
        assertThat(one).hasStatusOk();
        assertThat(one).bodyJson().extractingPath("$.handling[0]").isEqualTo("FRAGILE");
        assertThat(mvc.get().uri("/api/v1/shipments?destinationCode=C").exchange())
                .bodyJson().extractingPath("$.total").isEqualTo(2);

        // REMEASURE, then OK overwrites the same box, then a replayed OK returns 200
        MvcTestResult remeasure = post("/api/v1/boxes/measurements",
                measurement("\"999900000001\"", "REMEASURE", "null", "\"MEASURE_FAILED\""));
        assertThat(remeasure).hasStatus(HttpStatus.CREATED);
        assertThat(remeasure).bodyJson().extractingPath("$.status").isEqualTo("REMEASURE_WAITING");
        assertThat(remeasure).bodyJson().extractingPath("$.buffer.count").isEqualTo(0);
        int boxId = JsonPath.read(remeasure.getResponse().getContentAsString(), "$.boxId");

        String ok = measurement("\"999900000001\"", "OK", "{\"w\":42.1,\"d\":27.9,\"h\":16.1}", "null");
        MvcTestResult measured = post("/api/v1/boxes/measurements", ok);
        assertThat(measured).hasStatus(HttpStatus.CREATED);
        assertThat(measured).bodyJson().extractingPath("$.boxId").isEqualTo(boxId);
        assertThat(measured).bodyJson().extractingPath("$.status").isEqualTo("BUFFERED");
        assertThat(measured).bodyJson().extractingPath("$.buffer.count").isEqualTo(1);
        assertThat(post("/api/v1/boxes/measurements", ok)).hasStatus(HttpStatus.OK)
                .bodyJson().extractingPath("$.boxId").isEqualTo(boxId);
        // the REMEASURE (1차) is kept next to the OK (2차); a replay adds nothing
        MvcTestResult history = mvc.get().uri("/api/v1/boxes/" + boxId).exchange();
        assertThat(history).bodyJson().extractingPath("$.measurements.length()").isEqualTo(2);
        assertThat(history).bodyJson().extractingPath("$.measurements[0].status").isEqualTo("REMEASURE");
        assertThat(history).bodyJson().extractingPath("$.measurements[0].reason").isEqualTo("MEASURE_FAILED");
        assertThat(history).bodyJson().extractingPath("$.measurements[1].status").isEqualTo("OK");
        assertThat(history).bodyJson().extractingPath("$.measurements[1].measuredCm.w").isEqualTo(42.1);

        // vision decides REJECT (judgement-rules.md): two REMEASUREs with different reasons stay REMEASURE_WAITING,
        // then a REJECT with the tracking number overwrites the same box; later measurements do not revive it
        assertThat(post("/api/v1/boxes/measurements", measurement("\"999900000077\"", "REMEASURE", "null",
                "\"MEASURE_FAILED\""))).bodyJson().extractingPath("$.status").isEqualTo("REMEASURE_WAITING");
        MvcTestResult second = post("/api/v1/boxes/measurements", measurement("\"999900000077\"", "REMEASURE",
                "{\"w\":44,\"d\":28,\"h\":16}", "\"SIZE_MISMATCH\""));
        assertThat(second).bodyJson().extractingPath("$.status").isEqualTo("REMEASURE_WAITING");
        int twiceId = JsonPath.read(second.getResponse().getContentAsString(), "$.boxId");
        assertThat(post("/api/v1/boxes/measurements", measurement("\"999900000077\"", "REJECT",
                "{\"w\":44,\"d\":28,\"h\":16}", "\"QR_UNREADABLE\""))).hasStatus(HttpStatus.BAD_REQUEST);
        MvcTestResult rejectedByVision = post("/api/v1/boxes/measurements", measurement("\"999900000077\"", "REJECT",
                "{\"w\":44.6,\"d\":28,\"h\":16}", "\"SIZE_MISMATCH\""));
        assertThat(rejectedByVision).hasStatus(HttpStatus.CREATED);
        assertThat(rejectedByVision).bodyJson().extractingPath("$.boxId").isEqualTo(twiceId);
        assertThat(rejectedByVision).bodyJson().extractingPath("$.status").isEqualTo("REJECTED");
        assertThat(rejectedByVision).bodyJson().extractingPath("$.destinationId").isNotNull();
        assertThat(post("/api/v1/boxes/measurements", measurement("\"999900000077\"", "OK",
                "{\"w\":42,\"d\":28,\"h\":16}", "null"))).hasStatus(HttpStatus.OK)
                .bodyJson().extractingPath("$.status").isEqualTo("REJECTED");
        assertThat(mvc.get().uri("/api/v1/boxes/{id}", twiceId).exchange())
                .bodyJson().extractingPath("$.reason").isEqualTo("SIZE_MISMATCH");

        MvcTestResult box = mvc.get().uri("/api/v1/boxes/{id}", boxId).exchange();
        assertThat(box).hasStatusOk();
        assertThat(box).bodyJson().extractingPath("$.weightKg").isEqualTo(3.2);
        assertThat(box).bodyJson().extractingPath("$.measuredCm.w").isEqualTo(42.1);
        assertThat(box).bodyJson().extractingPath("$.reason").isNull();

        // errors
        assertThat(post("/api/v1/boxes/measurements", measurement("\"999900000002\"", "OK", "null", "null")))
                .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.error.code").isEqualTo("VALIDATION_ERROR");
        assertThat(post("/api/v1/boxes/measurements",
                measurement("\"999900000002\"", "OK", "{\"w\":120,\"d\":40,\"h\":30}", "null")))
                .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.error.code").isEqualTo("INVALID_DIMENSIONS");
        assertThat(post("/api/v1/boxes/measurements",
                measurement("\"12345\"", "OK", "{\"w\":42,\"d\":28,\"h\":16}", "null")))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.get().uri("/api/v1/boxes/{id}", 999999).exchange()).hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("BOX_NOT_FOUND");

        // QR unreadable: REJECT, stored without tracking number, destination or nominal size
        assertThat(post("/api/v1/boxes/measurements", measurement("null", "REMEASURE", "null", "\"QR_UNREADABLE\"")))
                .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.error.code").isEqualTo("VALIDATION_ERROR");
        assertThat(post("/api/v1/boxes/measurements", measurement("\"999900000099\"", "REJECT", "null", "null")))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/api/v1/boxes/measurements", measurement("null", "REJECT", "null", "\"MULTIPLE_BOXES\"")))
                .hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(post("/api/v1/boxes/measurements", "{\"destinationCode\":\"C\",\"status\":\"REMEASURE\","
                + "\"reason\":\"MEASURE_FAILED\",\"measuredAt\":\"2026-12-17T10:00:00+09:00\"}"))
                .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.error.code").isEqualTo("VALIDATION_ERROR");
        MvcTestResult rejected = post("/api/v1/boxes/measurements", "{\"status\":\"REJECT\","
                + "\"measuredCm\":{\"w\":30,\"d\":20,\"h\":10},\"measuredAt\":\"2026-12-17T10:00:00+09:00\"}");
        assertThat(rejected).hasStatus(HttpStatus.CREATED);
        assertThat(rejected).bodyJson().extractingPath("$.status").isEqualTo("REJECTED");
        assertThat(rejected).bodyJson().extractingPath("$.destinationId").isNull();
        assertThat(rejected).bodyJson().extractingPath("$.buffer").isNull();
        long rejectedId = ((Number) JsonPath.read(rejected.getResponse().getContentAsString(), "$.boxId")).longValue();
        MvcTestResult rejectedView = mvc.get().uri("/api/v1/boxes/{id}", rejectedId).exchange();
        assertThat(rejectedView).bodyJson().extractingPath("$.reason").isEqualTo("QR_UNREADABLE");
        assertThat(rejectedView).bodyJson().extractingPath("$.destinationCode").isNull();
        assertThat(rejectedView).bodyJson().extractingPath("$.nominalCm").isNull();
        assertThat(mvc.get().uri("/api/v1/boxes?status=REJECTED").exchange())
                .bodyJson().extractingPath("$.items[0].boxId").isEqualTo((int) rejectedId);
        assertThat(post("/api/v1/boxes/measurements", "{\"status\":\"REJECT\",\"measuredAt\":\"2026-12-17T10:00:00+09:00\"}"))
                .hasStatus(HttpStatus.CREATED); // a second unreadable box is a separate record

        // QR info registers an EXPECTED box and its measurement fills that same box (DT-34).
        // Real demo boxes (tracking number 9000…) are stored at 2x scale.
        assertThat(post("/api/v1/shipments", """
                {"items":[{"trackingNo":"900000000009","destinationCode":"C","nominalCm":{"w":12,"d":8.8,"h":6.2}}]}"""))
                .hasStatus(HttpStatus.CREATED);
        MvcTestResult expected = mvc.get().uri("/api/v1/boxes?status=EXPECTED").exchange();
        List<Integer> expectedIds = JsonPath.read(expected.getResponse().getContentAsString(),
                "$.items[?(@.trackingNo == '900000000009')].boxId");
        assertThat(expectedIds).hasSize(1);
        assertThat(expected).bodyJson().extractingPath("$.items[?(@.trackingNo == '900000000009')].nominalCm.w")
                .asArray().containsExactly(24.0);
        MvcTestResult real = post("/api/v1/boxes/measurements", """
                {"trackingNo":"900000000009","destinationCode":"C","nominalCm":{"w":12,"d":8.8,"h":6.2},
                 "measuredCm":{"w":12.1,"d":8.8,"h":6.2},"status":"OK","measuredAt":"2026-12-18T10:00:00+09:00"}""");
        assertThat(real).hasStatus(HttpStatus.CREATED);
        assertThat(real).bodyJson().extractingPath("$.boxId").isEqualTo(expectedIds.get(0));
        assertThat(real).bodyJson().extractingPath("$.status").isEqualTo("BUFFERED");
        assertThat(real).bodyJson().extractingPath("$.loadJobId").isNull(); // no simulation took it
        MvcTestResult realView = mvc.get().uri("/api/v1/boxes/{id}", expectedIds.get(0)).exchange();
        assertThat(realView).bodyJson().extractingPath("$.nominalCm.w").isEqualTo(24.0);
        assertThat(realView).bodyJson().extractingPath("$.measuredCm.w").isEqualTo(24.2);
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String measurement(String trackingNo, String status, String measured, String reason) {
        return """
                {"trackingNo":%s,"destinationCode":"C","nominalCm":{"w":42,"d":28,"h":16},"measuredCm":%s,
                 "status":"%s","reason":%s,"measuredAt":"2026-12-17T10:00:00+09:00"}"""
                .formatted(trackingNo, measured, status, reason);
    }
}
