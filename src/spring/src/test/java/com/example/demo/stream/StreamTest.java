package com.example.demo.stream;

import com.example.demo.algorithm.AlgorithmClient;
import com.example.demo.domain.Destination;
import com.example.demo.plan.PlanFlowTest;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.LoadJobRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/** GET /stream: events after commit, filtered by destination, replayed after Last-Event-ID. Destinations S1, S2. */
@SpringBootTest
@AutoConfigureMockMvc
class StreamTest {

    @Autowired MockMvc mockMvc;
    @Autowired MockMvcTester mvc;
    @Autowired DestinationRepository destinationRepository;
    @Autowired LoadJobRepository loadJobRepository;
    @MockitoBean AlgorithmClient algorithmClient;

    @Test
    void simulationEventsReachTheDestinationStreamAndAreReplayedAfterReconnect() throws Exception {
        when(algorithmClient.plan(any())).thenAnswer(inv -> PlanFlowTest.fakeResponse(inv.getArgument(0)));
        Destination s1 = destination("S1");
        Destination s2 = destination("S2");
        MvcResult onlyS1 = mockMvc.perform(get("/api/v1/stream").param("destinationId", s1.getId().toString()))
                .andExpect(request().asyncStarted()).andReturn();

        long jobId = PlanFlowTest.plannedJob(mvc, loadJobRepository, s1.getId(), "S1", "7301", 3);
        PlanFlowTest.plannedJob(mvc, loadJobRepository, s2.getId(), "S2", "7302", 3);
        String body = await(onlyS1, "plan.generated");

        List<String[]> events = events(body);
        assertThat(events).extracting(e -> e[1]).containsExactly("load-job.created", "plan.generated");
        assertThat(events.get(0)[2]).contains("\"loadJobId\":" + jobId).contains("\"boxCount\":3");
        assertThat(events.get(1)[2]).contains("\"palletCount\":1").contains("\"strategy\":\"A\"");

        // reconnect after the first event: only what came after it, still only S1
        MvcResult replay = mockMvc.perform(get("/api/v1/stream").param("destinationId", s1.getId().toString())
                        .header("Last-Event-ID", events.get(0)[0]))
                .andExpect(request().asyncStarted()).andReturn();
        assertThat(events(replay.getResponse().getContentAsString())).extracting(e -> e[1])
                .containsExactly("plan.generated");

        // the same events are kept for GET /events, filtered by destination, type and text, newest first
        var s1Events = mvc.get().uri("/api/v1/events?destinationId={d}&type=load-job.created", s1.getId()).exchange();
        assertThat(s1Events).hasStatusOk();
        assertThat(s1Events).bodyJson().extractingPath("$.total").isEqualTo(1);
        assertThat(s1Events).bodyJson().extractingPath("$.items[0].data.loadJobId").isEqualTo((int) jobId);
        assertThat(s1Events).bodyJson().extractingPath("$.items[0].destinationId").isEqualTo(s1.getId().intValue());
        assertThat(mvc.get().uri("/api/v1/events?destinationId={d}&q={q}", s1.getId(), "\"STRATEGY\":\"A\"").exchange())
                .bodyJson().extractingPath("$.items[0].type").isEqualTo("plan.generated");
        assertThat(mvc.get().uri("/api/v1/events?destinationId={d}&from={f}", s1.getId(), "2999-01-01T00:00:00Z")
                .exchange()).bodyJson().extractingPath("$.total").isEqualTo(0);
    }

    /** [id, event, data] per event, in order. */
    private static List<String[]> events(String body) {
        List<String[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("id:(\\d+)\\nevent:([^\\n]+)\\ndata:([^\\n]*)\\n").matcher(body);
        while (m.find()) {
            out.add(new String[]{m.group(1), m.group(2), m.group(3)});
        }
        return out;
    }

    private static String await(MvcResult result, String eventName) throws Exception {
        for (int i = 0; i < 50 && !result.getResponse().getContentAsString().contains("event:" + eventName); i++) {
            Thread.sleep(100);
        }
        return result.getResponse().getContentAsString();
    }

    private Destination destination(String code) {
        return destinationRepository.findByCode(code).orElseGet(() -> destinationRepository.save(
                new Destination(code, "test " + code, 10, destinationRepository.findByCode("A").orElseThrow()
                        .getPalletType())));
    }
}
