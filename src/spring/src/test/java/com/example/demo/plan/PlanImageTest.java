package com.example.demo.plan;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.RemeasureReason;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.LoadJobRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.nio.file.Path;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** PUT/GET /plans/{planId}/pallets/{palletSeq}/image (and its stacking scenes) into a temporary folder. Destinations I1, I2. */
@SpringBootTest
@AutoConfigureMockMvc
class PlanImageTest {

    @TempDir
    static Path dir;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("storage.images-dir", () -> dir.toString());
    }

    @Autowired MockMvcTester mvc;
    @Autowired BoxRepository boxRepository;
    @Autowired DestinationRepository destinationRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void unrealUploadsAPalletPictureAndTheWebReadsIt() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> PlanFlowTest.fakeResponse(inv.getArgument(0)));
        Destination i1 = destinationRepository.save(new Destination("I1", "test I1", 10,
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long jobId = PlanFlowTest.plannedJob(mvc, loadJobRepository, i1.getId(), "I1", "7601", 3);
        String plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", jobId).exchange().getResponse().getContentAsString();
        long planId = ((Number) JsonPath.read(plans, "$.items[0].planId")).longValue();
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3};

        assertThat(mvc.get().uri("/api/v1/plans/{id}/pallets/1/image", planId).exchange()).hasStatus(404)
                .bodyJson().extractingPath("$.error.code").isEqualTo("IMAGE_NOT_FOUND");
        MvcTestResult uploaded = put(planId, 1, png);
        assertThat(uploaded).hasStatusOk();
        assertThat(uploaded).bodyJson().extractingPath("$.palletCount").isEqualTo(1);
        assertThat(uploaded).bodyJson().extractingPath("$.url")
                .isEqualTo("/api/v1/plans/" + planId + "/pallets/1/image");
        assertThat(dir.resolve("plan-" + planId + "-p1.png")).exists();

        MvcTestResult image = mvc.get().uri("/api/v1/plans/{id}/pallets/1/image", planId).exchange();
        assertThat(image).hasStatusOk().hasContentType(MediaType.IMAGE_PNG);
        assertThat(image.getResponse().getContentAsByteArray()).isEqualTo(png);

        assertThat(put(planId, 2, png)).hasStatus(400).bodyJson().extractingPath("$.error.code").isEqualTo("PALLET_NOT_IN_PLAN");
        assertThat(put(planId, 1, "not a png".getBytes())).hasStatus(400)
                .bodyJson().extractingPath("$.error.code").isEqualTo("INVALID_IMAGE");
        assertThat(put(999999, 1, png)).hasStatus(404);

        // DT-45: the loaded pallet, accepted while the execution is still READY
        MvcTestResult confirmed = mvc.post().uri("/api/v1/load-jobs/{id}/confirm", jobId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"planId\":" + planId + "}").exchange();
        long executionId = ((Number) JsonPath.read(confirmed.getResponse().getContentAsString(), "$.executionId")).longValue();
        String executionUrl = "/api/v1/executions/" + executionId + "/image";
        assertThat(mvc.get().uri(executionUrl).exchange()).hasStatus(404)
                .bodyJson().extractingPath("$.error.code").isEqualTo("IMAGE_NOT_FOUND");
        MvcTestResult loaded = put(executionUrl, png);
        assertThat(loaded).hasStatusOk();
        assertThat(loaded).bodyJson().extractingPath("$.destinationId").isEqualTo(i1.getId().intValue());
        assertThat(loaded).bodyJson().extractingPath("$.palletSeq").isEqualTo(1);
        assertThat(loaded).bodyJson().extractingPath("$.url").isEqualTo(executionUrl);
        assertThat(mvc.get().uri(executionUrl).exchange().getResponse().getContentAsByteArray()).isEqualTo(png);
        assertThat(put("/api/v1/executions/999999/image", png)).hasStatus(404)
                .bodyJson().extractingPath("$.error.code").isEqualTo("EXECUTION_NOT_FOUND");

        // DT-45: a QR-unreadable box has no destination and can have both pictures
        long boxId = boxRepository.save(new Box(null, null, MeasurementStatus.REJECT, RemeasureReason.QR_UNREADABLE,
                null, null, OffsetDateTime.now())).getId();
        MvcTestResult reject = put("/api/v1/boxes/" + boxId + "/images/reject", png);
        assertThat(reject).hasStatusOk();
        assertThat(reject).bodyJson().extractingPath("$.kind").isEqualTo("REJECT");
        assertThat(reject).bodyJson().extractingPath("$.destinationId").isNull();
        assertThat(mvc.get().uri("/api/v1/boxes/{id}/images/remeasure", boxId).exchange()).hasStatus(404);
        byte[] other = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 9};
        assertThat(put("/api/v1/boxes/" + boxId + "/images/remeasure", other)).hasStatusOk();
        assertThat(mvc.get().uri("/api/v1/boxes/{id}/images/reject", boxId).exchange()
                .getResponse().getContentAsByteArray()).isEqualTo(png);
        assertThat(mvc.get().uri("/api/v1/boxes/{id}/images/remeasure", boxId).exchange()
                .getResponse().getContentAsByteArray()).isEqualTo(other);
        assertThat(put("/api/v1/boxes/999999/images/reject", png)).hasStatus(404)
                .bodyJson().extractingPath("$.error.code").isEqualTo("BOX_NOT_FOUND");
        assertThat(put("/api/v1/boxes/" + boxId + "/images/reject", "not a png".getBytes())).hasStatus(400);
    }

    @Test
    void unrealUploadsStackingScenesAndTheWebReadsThem() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> PlanFlowTest.fakeResponse(inv.getArgument(0)));
        Destination i2 = destinationRepository.save(new Destination("I2", "test I2", 10,
                destinationRepository.findByCode("A").orElseThrow().getPalletType()));
        long jobId = PlanFlowTest.plannedJob(mvc, loadJobRepository, i2.getId(), "I2", "7602", 3);
        String plans = mvc.get().uri("/api/v1/load-jobs/{id}/plans", jobId).exchange().getResponse().getContentAsString();
        long planId = ((Number) JsonPath.read(plans, "$.items[0].planId")).longValue();
        String scene = "/api/v1/plans/" + planId + "/pallets/1/steps/%d/image";
        byte[] jpg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};

        assertThat(mvc.get().uri(scene.formatted(2)).exchange()).hasStatus(404)
                .bodyJson().extractingPath("$.error.code").isEqualTo("IMAGE_NOT_FOUND");
        MvcTestResult uploaded = putJpeg(scene.formatted(2), jpg);
        assertThat(uploaded).hasStatusOk();
        assertThat(uploaded).bodyJson().extractingPath("$.step").isEqualTo(2);
        assertThat(uploaded).bodyJson().extractingPath("$.boxCount").isEqualTo(3);
        assertThat(uploaded).bodyJson().extractingPath("$.url").isEqualTo(scene.formatted(2));
        assertThat(dir.resolve("plan-" + planId + "-p1-s2.jpg")).exists();

        MvcTestResult image = mvc.get().uri(scene.formatted(2)).exchange();
        assertThat(image).hasStatusOk().hasContentType(MediaType.IMAGE_JPEG);
        assertThat(image.getResponse().getContentAsByteArray()).isEqualTo(jpg);
        byte[] again = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 9};
        assertThat(putJpeg(scene.formatted(2), again)).hasStatusOk();
        assertThat(mvc.get().uri(scene.formatted(2)).exchange().getResponse().getContentAsByteArray()).isEqualTo(again);

        // the 3 boxes are all on pallet 1: scenes 1~3 only
        assertThat(putJpeg(scene.formatted(3), jpg)).hasStatusOk();
        assertThat(putJpeg(scene.formatted(4), jpg)).hasStatus(400)
                .bodyJson().extractingPath("$.error.code").isEqualTo("STEP_NOT_IN_PALLET");
        assertThat(putJpeg(scene.formatted(0), jpg)).hasStatus(400)
                .bodyJson().extractingPath("$.error.code").isEqualTo("STEP_NOT_IN_PALLET");
        assertThat(putJpeg("/api/v1/plans/" + planId + "/pallets/2/steps/1/image", jpg)).hasStatus(400)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PALLET_NOT_IN_PLAN");
        assertThat(putJpeg(scene.formatted(1), "not a jpg".getBytes())).hasStatus(400)
                .bodyJson().extractingPath("$.error.code").isEqualTo("INVALID_IMAGE");
        assertThat(putJpeg("/api/v1/plans/999999/pallets/1/steps/1/image", jpg)).hasStatus(404)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PLAN_NOT_FOUND");
        // a PNG body is not a scene, and the pallet picture still takes PNG only
        assertThat(mvc.put().uri(scene.formatted(1)).contentType(MediaType.IMAGE_PNG).content(jpg).exchange()).hasStatus(415);
        assertThat(mvc.put().uri("/api/v1/plans/{id}/pallets/1/image", planId).contentType(MediaType.IMAGE_JPEG)
                .content(jpg).exchange()).hasStatus(415);
    }

    private MvcTestResult putJpeg(String url, byte[] body) {
        return mvc.put().uri(url).contentType(MediaType.IMAGE_JPEG).content(body).exchange();
    }

    private MvcTestResult put(long planId, int palletSeq, byte[] body) {
        return put("/api/v1/plans/" + planId + "/pallets/" + palletSeq + "/image", body);
    }

    private MvcTestResult put(String url, byte[] body) {
        return mvc.put().uri(url).contentType(MediaType.IMAGE_PNG).content(body).exchange();
    }
}
