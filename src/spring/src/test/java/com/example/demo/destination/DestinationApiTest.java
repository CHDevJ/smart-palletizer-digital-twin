package com.example.demo.destination;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
class DestinationApiTest {

    @Autowired MockMvcTester mvc;

    @Test
    void destinationsAndPalletTypes() throws Exception {
        MvcTestResult pallets = mvc.get().uri("/api/v1/pallet-types").exchange();
        assertThat(pallets).hasStatusOk();
        assertThat(pallets).bodyJson().extractingPath("$.items[0].lengthCm").isEqualTo(110.0);
        assertThat(pallets).bodyJson().extractingPath("$.items[0].maxStackHeightCm").isEqualTo(135.0);
        int palletTypeId = JsonPath.read(pallets.getResponse().getContentAsString(), "$.items[0].palletTypeId");

        MvcTestResult list = mvc.get().uri("/api/v1/destinations").exchange();
        assertThat(list).hasStatusOk();
        assertThat(list).bodyJson().extractingPath("$.items[*].code").asArray().contains("A", "B", "C", "D");

        // create with default buffer capacity, then duplicate code
        String body = "{\"code\":\"E\",\"name\":\"강원\",\"palletTypeId\":" + palletTypeId + "}";
        MvcTestResult created = post(body);
        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created).bodyJson().extractingPath("$.bufferCapacity").isEqualTo(10);
        assertThat(created).bodyJson().extractingPath("$.active").isEqualTo(true);
        int id = JsonPath.read(created.getResponse().getContentAsString(), "$.destinationId");
        assertThat(post(body)).hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.error.code").isEqualTo("DUPLICATE_CODE");
        assertThat(post("{\"code\":\"F\",\"name\":\"x\",\"palletTypeId\":999}")).hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("PALLET_TYPE_NOT_FOUND");
        assertThat(post("{\"code\":\"F\",\"name\":\"x\",\"bufferCapacity\":0,\"palletTypeId\":1}"))
                .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.error.code").isEqualTo("VALIDATION_ERROR");

        // patch only what is sent
        MvcTestResult patched = patch(id, "{\"bufferCapacity\":5,\"active\":false}");
        assertThat(patched).hasStatusOk();
        assertThat(patched).bodyJson().extractingPath("$.name").isEqualTo("강원");
        assertThat(patched).bodyJson().extractingPath("$.bufferCapacity").isEqualTo(5);
        assertThat(patched).bodyJson().extractingPath("$.active").isEqualTo(false);
        assertThat(patch(999999, "{\"name\":\"x\"}")).hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.error.code").isEqualTo("DESTINATION_NOT_FOUND");
        assertThat(patch(id, "{\"name\":\"\"}")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private MvcTestResult post(String body) {
        return mvc.post().uri("/api/v1/destinations").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult patch(long id, String body) {
        return mvc.patch().uri("/api/v1/destinations/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(body).exchange();
    }
}
