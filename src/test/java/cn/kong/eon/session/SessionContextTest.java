package cn.kong.eon.session;

import cn.kong.agent.engine.AgentRuntime;
import cn.kong.eon.runtime.RunState;
import cn.kong.eon.sse.SessionChannel;
import cn.kong.eon.sse.SessionStreamRegistry;
import cn.kong.eon.testing.FakeIdentityConfig;
import cn.kong.eon.testing.FakeLlmConfig;
import cn.kong.eon.testing.FakeLlmPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({FakeLlmConfig.class, FakeIdentityConfig.class})
class SessionContextTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private FakeLlmPort fakeLlm;
    @Autowired
    private AgentRuntime engine;
    @Autowired
    private SessionStreamRegistry streams;
    @Autowired
    private RunState runState;

    @BeforeEach
    void reset() {
        fakeLlm.clear();
    }

    @Test
    void contextUsageIsComputedAndOwnershipEnforced() throws Exception {
        String openId = openId("ctx");
        fakeLlm.enqueueText("答案");
        JsonNode accepted = submitChat(openId, "问题", null);
        String sessionId = accepted.path("session_id").asText();
        awaitFinished(sessionId, 1);

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/context").header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usable_input").isNumber())
                .andExpect(jsonPath("$.used_input_tokens").isNumber());

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/context").header("Authorization", "Bearer other-user"))
                .andExpect(status().isNotFound());
    }

    @Test
    void compactWhenIdleSucceeds() throws Exception {
        String openId = openId("compact");
        fakeLlm.enqueueText("答案");
        JsonNode accepted = submitChat(openId, "问题", null);
        String sessionId = accepted.path("session_id").asText();
        awaitFinished(sessionId, 1);

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/compact").header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.compacted").value(true));
    }

    @Test
    void deleteRunningSessionConflicts() throws Exception {
        String openId = openId("del");
        fakeLlm.enqueueSlowText("slow", 2_000);
        JsonNode accepted = submitChat(openId, "slow", null);
        String sessionId = accepted.path("session_id").asText();
        awaitActive(sessionId);
        mockMvc.perform(delete("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + openId))
                .andExpect(status().isConflict());
        awaitFinished(sessionId, 1);
    }

    private JsonNode submitChat(String openId, String message, String sessionId) throws Exception {
        ObjectNode body = mapper.createObjectNode();
        body.put("message", message);
        if (sessionId != null) {
            body.put("session_id", sessionId);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/chat")
                        .header("Authorization", "Bearer " + openId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.toString()))
                .andExpect(status().isAccepted())
                .andReturn();
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    private void awaitActive(String sessionId) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            if (runState.isRunning(sessionId)) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("run 未进入运行态: " + sessionId);
    }

    private void awaitFinished(String sessionId, int count) throws Exception {
        for (int i = 0; i < 300; i++) {
            SessionChannel channel = streams.find(sessionId);
            if (channel != null) {
                List<SessionChannel.Frame> finished = channel.frames().stream()
                        .filter(frame -> "run_finished".equals(frame.name())).toList();
                if (finished.size() >= count) {
                    return;
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("run 未在时限内完成: " + sessionId);
    }

    private static String openId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}