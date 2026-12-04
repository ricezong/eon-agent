package cn.kong.eon.session;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.port.interaction.InteractionChannel;
import cn.kong.eon.interaction.ApprovalService;
import cn.kong.eon.interaction.AskChannel;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.testing.FakeIdentityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 会话详情要带回阻塞中的提问与审批：刷新页面后前端据此恢复卡片。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeIdentityConfig.class)
class SessionPendingInteractionTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private SessionRepository sessions;
    @Autowired
    private AskChannel askChannel;
    @Autowired
    private ApprovalService approvalService;

    @Test
    void detailCarriesPendingQuestionAndApproval() throws Exception {
        String userId = "pending-" + UUID.randomUUID().toString().substring(0, 8);
        String sessionId = UUID.randomUUID().toString();
        sessions.create(sessionId, userId, "待交互");

        InteractionChannel.Question question = new InteractionChannel.Question(
                sessionId + ":" + UUID.randomUUID(), "确认范围",
                List.of(new InteractionChannel.Question.Ask("ask-1", "你想找哪类资源？",
                        List.of(new InteractionChannel.Question.Option("opt-1", "音乐")), false)));
        ToolCall call = new ToolCall("call-1", "write_file",
                "{\"path\":\"download/report.md\",\"content\":\"x\"}");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            pool.submit(() -> askChannel.ask(question, Duration.ofSeconds(10)));
            pool.submit(() -> approvalService.approve(sessionId, call));
            awaitPending(sessionId);

            mockMvc.perform(get("/api/v1/sessions/" + sessionId)
                            .header("Authorization", "Bearer " + userId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.pending_question.question_id").value(question.id()))
                    .andExpect(jsonPath("$.pending_question.questions[0].id").value("ask-1"))
                    .andExpect(jsonPath("$.pending_question.questions[0].text").value("你想找哪类资源？"))
                    .andExpect(jsonPath("$.pending_question.questions[0].options[0].label").value("音乐"))
                    .andExpect(jsonPath("$.pending_approval.call_id").value("call-1"))
                    .andExpect(jsonPath("$.pending_approval.name").value("write_file"))
                    .andExpect(jsonPath("$.pending_approval.arguments.path").value("download/report.md"));
        } finally {
            askChannel.cancelSession(sessionId);
            approvalService.cancelSession(sessionId);
            pool.shutdownNow();
        }
    }

    @Test
    void detailOmitsPendingWhenNothingWaits() throws Exception {
        String userId = "idle-" + UUID.randomUUID().toString().substring(0, 8);
        String sessionId = UUID.randomUUID().toString();
        sessions.create(sessionId, userId, "空闲");

        mockMvc.perform(get("/api/v1/sessions/" + sessionId)
                        .header("Authorization", "Bearer " + userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending_question").doesNotExist())
                .andExpect(jsonPath("$.pending_approval").doesNotExist());
    }

    private void awaitPending(String sessionId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            if (askChannel.pendingQuestion(sessionId).isPresent()
                    && approvalService.pendingCall(sessionId).isPresent()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new IllegalStateException("待答问题与待审批未在 5 秒内就绪");
    }
}
