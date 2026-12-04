package cn.kong.eon.session;

import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.agent.engine.loop.TerminalReason;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.testing.FakeIdentityConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeIdentityConfig.class)
class SessionAccessTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private SessionRepository sessions;
    @Autowired
    private ApplicationEventPublisher events;

    @Test
    void missingOrInvalidIdentityIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/sessions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("scan_required"));

        mockMvc.perform(get("/api/v1/sessions").header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("scan_required"));

        mockMvc.perform(get("/api/v1/sessions").header("Authorization", "Bearer ../state.json"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("scan_required"));
    }

    @Test
    void sessionsAreIsolatedByOwner() throws Exception {
        String aliceId = unique("owner-a");
        String bobId = unique("owner-b");

        String sessionId = UUID.randomUUID().toString();
        sessions.create(sessionId, aliceId, "Alice session");

        mockMvc.perform(get("/api/v1/sessions").header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].session_id").value(sessionId))
                .andExpect(jsonPath("$.items[0].running").value(false));
        events.publishEvent(new RuntimeEvent.RunStarted(sessionId));
        mockMvc.perform(get("/api/v1/sessions").header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].running").value(true));
        mockMvc.perform(delete("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isConflict());
        events.publishEvent(new RuntimeEvent.RunFinished(sessionId, TerminalReason.END_TURN, "", null, 0));
        mockMvc.perform(get("/api/v1/sessions").header("Authorization", "Bearer " + bobId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        mockMvc.perform(get("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + bobId))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + bobId))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isNoContent());
        assertThat(sessions.find(aliceId, sessionId)).isEmpty();
    }

    @Test
    void paginatesSessionsWithCursor() throws Exception {
        String openId = unique("pager");
        for (int i = 0; i < 3; i++) {
            sessions.create(UUID.randomUUID().toString(), openId, "page-" + i);
        }

        MvcResult first = mockMvc.perform(get("/api/v1/sessions?limit=2").header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andReturn();
        String cursor = mapper.readTree(first.getResponse().getContentAsString()).path("next_cursor").asText();
        assertThat(cursor).isNotBlank();

        mockMvc.perform(get("/api/v1/sessions?limit=2&cursor=" + cursor).header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.next_cursor").doesNotExist());
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
