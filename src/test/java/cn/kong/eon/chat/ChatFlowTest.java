package cn.kong.eon.chat;

import cn.kong.agent.engine.AgentRuntime;
import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.msg.Role;
import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.transcript.TranscriptPort;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.quota.TokenQuotaService;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({FakeLlmConfig.class, FakeIdentityConfig.class})
class ChatFlowTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private FakeLlmPort fakeLlm;
    @Autowired
    private AgentRuntime engine;
    @Autowired
    private TranscriptPort transcript;
    @Autowired
    private EonProperties properties;
    @Autowired
    private SessionStreamRegistry streams;
    @Autowired
    private RunState runState;
    @Autowired
    private TokenQuotaService quota;

    @BeforeEach
    void reset() {
        fakeLlm.clear();
    }

    @Test
    void runsToolThenTextAndBuffersSseFrames() throws Exception {
        String openId = openId("chat");
        fakeLlm.enqueueTools(new ToolCall("call-1", "list_dir", "{}"));
        fakeLlm.enqueueText("已完成列目录。");

        JsonNode accepted = submitChat(openId, "列一下目录", null);
        String sessionId = accepted.path("session_id").asText();
        assertThat(accepted.path("stream_url").asText())
                .isEqualTo("/api/v1/sessions/" + sessionId + "/events");
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        assertThat(fakeLlm.requests()).hasSize(2);
        assertThat(fakeLlm.requests().get(1).messages())
                .anyMatch(message -> message.role() == Role.TOOL);

        var records = transcript.replay(sessionId, 1);
        assertThat(records).hasSize(4);
        assertThat(records.get(0).msg().role()).isEqualTo(Role.USER);
        assertThat(records.get(1).msg().toolCalls()).hasSize(1);
        assertThat(records.get(2).msg().role()).isEqualTo(Role.TOOL);
        assertThat(records.get(3).msg().text()).isEqualTo("已完成列目录。");

        mockMvc.perform(get("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.context_usage.used_input_tokens").isNumber())
                .andExpect(jsonPath("$.context_usage.usable_input").isNumber())
                .andExpect(jsonPath("$.context_usage.system_prompt_tokens").isNumber());

        List<String> eventNames = streams.find(sessionId).frames().stream()
                .map(SessionChannel.Frame::name).toList();
        assertThat(eventNames).contains("turn_started", "message_start", "content_block_delta",
                "tool_started", "tool_finished", "run_finished");
        assertThat(streams.find(sessionId).frames().get(0).json())
                .contains("\"session_id\":\"" + sessionId + "\"");
    }

    @Test
    void secondConcurrentChatOnSameSessionReturnsConflict() throws Exception {
        String openId = openId("busy");
        fakeLlm.enqueueSlowText("first", 1_000);
        JsonNode accepted = submitChat(openId, "first", null);
        String sessionId = accepted.path("session_id").asText();
        awaitActive(sessionId);
        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + openId)
                        .content("{\"message\":\"second\",\"session_id\":\"" + sessionId + "\"}"))
                .andExpect(status().isConflict());
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
    }

    @Test
    void sessionReloadsFromTranscriptAfterCacheEviction() throws Exception {
        String openId = openId("reload");
        fakeLlm.enqueueText("第一轮答案");
        JsonNode first = submitChat(openId, "第一轮问题", null);
        String sessionId = first.path("session_id").asText();
        awaitFinished(sessionId, 1);
        assertThat(engine.evict(sessionId)).isTrue();

        fakeLlm.enqueueText("第二轮答案");
        submitChat(openId, "第二轮问题", sessionId);
        awaitFinished(sessionId, 2);
        assertThat(fakeLlm.requests().get(fakeLlm.requests().size() - 1).messages())
                .anyMatch(message -> message.text() != null && message.text().contains("第一轮问题"))
                .anyMatch(message -> message.text() != null && message.text().contains("第一轮答案"));
    }

    @Test
    void interruptStopsRunQuickly() throws Exception {
        String openId = openId("interrupt");
        fakeLlm.enqueueSlowTools(1_200, new ToolCall("call-1", "list_dir", "{}"));
        JsonNode accepted = submitChat(openId, "slow task", null);
        String sessionId = accepted.path("session_id").asText();
        awaitActive(sessionId);

        long started = System.nanoTime();
        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/interrupt")
                        .header("Authorization", "Bearer " + openId))
                .andExpect(status().isAccepted());
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("aborted");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
        assertThat(elapsedMillis).isLessThan(2_500);
    }

    @Test
    void todoAndMemoryArePersistedAndVisible() throws Exception {
        String openId = openId("memory");
        fakeLlm.enqueueTools(
                new ToolCall("todo-1", "todo_write",
                        "{\"todos\":[{\"content\":\"查政策原文\",\"status\":\"in_progress\"}]}"),
                new ToolCall("mem-1", "update_memory", "{\"content\":\"用户偏好中文来源\"}"));
        fakeLlm.enqueueText("记住了。");
        JsonNode accepted = submitChat(openId, "记住我的偏好", null);
        String sessionId = accepted.path("session_id").asText();
        awaitFinished(sessionId, 1);

        mockMvc.perform(get("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.todos[0].content").value("查政策原文"));

        fakeLlm.enqueueText("沿用偏好。");
        JsonNode second = submitChat(openId, "再来一次", null);
        awaitFinished(second.path("session_id").asText(), 1);
        assertThat(fakeLlm.requests().get(fakeLlm.requests().size() - 1).messages())
                .anyMatch(message -> message.text() != null && message.text().contains("用户偏好中文来源"));
    }

    @Test
    void todosArePersistedAcrossEviction() throws Exception {
        String openId = openId("todo");
        fakeLlm.enqueueTools(
                new ToolCall("todo-1", "todo_write",
                        "{\"todos\":[{\"content\":\"查政策原文\",\"status\":\"in_progress\"}]}"));
        fakeLlm.enqueueText("已记录待办。");
        JsonNode accepted = submitChat(openId, "调研政策", null);
        String sessionId = accepted.path("session_id").asText();
        awaitFinished(sessionId, 1);

        mockMvc.perform(get("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.todos[0].content").value("查政策原文"));

        assertThat(engine.evict(sessionId)).isTrue();
        mockMvc.perform(get("/api/v1/sessions/" + sessionId).header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.todos[0].content").value("查政策原文"));
    }

    @Test
    void compactRejectedWhenQuotaExhausted() throws Exception {
        String openId = openId("compact-quota");
        fakeLlm.enqueueText("好的");
        JsonNode accepted = submitChat(openId, "你好", null);
        String sessionId = accepted.path("session_id").asText();
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");

        quota.account(openId, sessionId, "seed", 2_000_000, 0);
        assertThat(quota.view(openId).exhausted()).isTrue();

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/compact")
                        .header("Authorization", "Bearer " + openId))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("token_quota_exceeded"));
    }

    @Test
    void freeTextQuestionAcceptsPastedUrl() throws Exception {
        String openId = openId("freetext");
        fakeLlm.enqueueTools(new ToolCall("ask-url", "ask_question",
                "{\"title\":\"视频链接\",\"questions\":[{\"id\":\"url\",\"text\":\"请粘贴视频详情页地址\",\"options\":[]}]}"));
        fakeLlm.enqueueText("收到链接。");
        JsonNode accepted = submitChat(openId, "找视频", null);
        String sessionId = accepted.path("session_id").asText();
        String questionId = awaitFrame(sessionId, "question_asked").path("question_id").asText();

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/answer")
                        .header("Authorization", "Bearer " + openId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question_id":"%s","answers":[{"ask_id":"url","labels":[],"other":"https://v.qq.com/x/cover/abc.html"}]}
                                """.formatted(questionId)))
                .andExpect(status().isAccepted());

        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        assertThat(transcript.replay(sessionId, 1))
                .anyMatch(record -> record.msg().text() != null
                        && record.msg().text().contains("https://v.qq.com/x/cover/abc.html"));
    }

    @Test
    void askQuestionBlocksUntilAnswerThenContinues() throws Exception {
        String openId = openId("ask");
        fakeLlm.enqueueTools(new ToolCall("ask-1", "ask_question",
                "{\"title\":\"确认\",\"questions\":[{\"id\":\"q1\",\"text\":\"选哪个？\","
                        + "\"options\":[{\"id\":\"a\",\"label\":\"A\"}],\"multiple\":false}]}"));
        fakeLlm.enqueueText("收到答案。");
        JsonNode accepted = submitChat(openId, "需要确认", null);
        String sessionId = accepted.path("session_id").asText();
        String questionId = awaitFrame(sessionId, "question_asked").path("question_id").asText();

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/answer")
                        .header("Authorization", "Bearer " + openId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question_id":"%s","answers":[{"ask_id":"q1","labels":["A"]}]}
                                """.formatted(questionId)))
                .andExpect(status().isAccepted());

        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        assertThat(transcript.replay(sessionId, 1))
                .anyMatch(record -> record.msg().text() != null
                        && record.msg().text().contains("用户回答"));
    }

    @Test
    void destructiveWriteRequiresApproval() throws Exception {
        String openId = openId("approval");
        fakeLlm.enqueueTools(new ToolCall("write-1", "write_file",
                "{\"path\":\"download/note.txt\",\"content\":\"hello eon\"}"));
        fakeLlm.enqueueText("已写入。");
        JsonNode accepted = submitChat(openId, "写文件", null);
        String sessionId = accepted.path("session_id").asText();
        JsonNode approval = awaitFrame(sessionId, "approval_requested");
        String callId = approval.path("call_id").asText();

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/approvals/" + callId)
                        .header("Authorization", "Bearer " + openId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"allowed\":true}"))
                .andExpect(status().isAccepted());

        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        Path workspaceFile = Path.of(properties.storage().baseDir())
                .resolve(sessionId).resolve("download").resolve("note.txt");
        assertThat(workspaceFile).exists();
        assertThat(Files.readString(workspaceFile)).isEqualTo("hello eon");
    }

    @Test
    void deniedApprovalBlocksWrite() throws Exception {
        String openId = openId("deny");
        fakeLlm.enqueueTools(new ToolCall("write-1", "write_file",
                "{\"path\":\"download/nope.txt\",\"content\":\"x\"}"));
        fakeLlm.enqueueText("好的，不写了。");
        JsonNode accepted = submitChat(openId, "写文件", null);
        String sessionId = accepted.path("session_id").asText();
        String callId = awaitFrame(sessionId, "approval_requested").path("call_id").asText();

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/approvals/" + callId)
                        .header("Authorization", "Bearer " + openId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"allowed\":false}"))
                .andExpect(status().isAccepted());

        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        Path workspaceFile = Path.of(properties.storage().baseDir())
                .resolve(sessionId).resolve("download").resolve("nope.txt");
        assertThat(workspaceFile).doesNotExist();
    }

    @Test
    void continuesAfterTruncatedOutput() throws Exception {
        String openId = openId("truncated");
        fakeLlm.enqueueTruncated("半截回复");
        fakeLlm.enqueueText("完整回复");
        JsonNode accepted = submitChat(openId, "讲一个长故事", null);
        String sessionId = accepted.path("session_id").asText();
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        assertThat(fakeLlm.requests()).hasSize(2);
    }

    @Test
    void insertSteerIsConsumedAtNextTurnAndTranscripted() throws Exception {
        String openId = openId("steer");
        fakeLlm.enqueueSlowTools(1_500, new ToolCall("call-steer", "list_dir", "{}"));
        fakeLlm.enqueueText("已按引导处理。");
        JsonNode accepted = submitChat(openId, "先列目录", null);
        String sessionId = accepted.path("session_id").asText();
        awaitActive(sessionId);

        mockMvc.perform(post("/api/v1/sessions/" + sessionId + "/steer")
                        .header("Authorization", "Bearer " + openId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"注意检查空目录\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(true));

        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        assertThat(fakeLlm.requests().get(1).messages())
                .anyMatch(message -> message.text() != null && message.text().contains("注意检查空目录"));
        assertThat(transcript.replay(sessionId, 1))
                .anyMatch(record -> "注意检查空目录".equals(record.msg().text()));
    }

    @Test
    void bundledTextFileBecomesContentRef() throws Exception {
        String openId = openId("paste");
        fakeLlm.enqueueText("已读文件。");
        String longText = "政策原文段落。".repeat(3000);
        JsonNode accepted = submitChat(openId, "读这份材料", null,
                new MockMultipartFile("files", "material.txt", "text/plain",
                        longText.getBytes(StandardCharsets.UTF_8)));
        String sessionId = accepted.path("session_id").asText();
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        var user = transcript.replay(sessionId, 1).get(0).msg();
        assertThat(user.text()).startsWith("读这份材料");
        assertThat(user.content()).hasSize(1);
        assertThat(user.content().get(0).kind()).isEqualTo(ContentKind.FILE);
        Path dir = Path.of(properties.storage().baseDir())
                .resolve(sessionId).resolve("upload");
        try (var files = Files.list(dir)) {
            Path saved = files.findFirst().orElseThrow();
            assertThat(Files.readString(saved)).isEqualTo(longText); // 全文落盘可回查
        }
    }

    @Test
    void bundledImageRunsWithContentRef() throws Exception {
        String openId = openId("img");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", bos);
        fakeLlm.enqueueText("看到图了。");
        JsonNode accepted = submitChat(openId, "看图", null,
                new MockMultipartFile("files", "shot.png", "image/png", bos.toByteArray()));
        String sessionId = accepted.path("session_id").asText();
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        assertThat(fakeLlm.requests().get(fakeLlm.requests().size() - 1).messages())
                .anyMatch(m -> m.role() == Role.USER && !m.content().isEmpty());
    }

    @Test
    void attachmentOnlySendAllowed() throws Exception {
        String openId = openId("only");
        fakeLlm.enqueueText("收到附件。");
        JsonNode accepted = submitChat(openId, "", null,
                new MockMultipartFile("files", "note.txt", "text/plain",
                        "附件内容".getBytes(StandardCharsets.UTF_8)));
        String sessionId = accepted.path("session_id").asText();
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");
        var msg = transcript.replay(sessionId, 1).get(0).msg();
        assertThat(msg.content()).hasSize(1);
        assertThat(msg.content().get(0).kind()).isEqualTo(ContentKind.FILE);
    }

    @Test
    void resourceSearchToolsAreRegisteredAndEmitViews() throws Exception {
        String openId = openId("resource");
        fakeLlm.enqueueTools(
                new ToolCall("m-1", "music_search", "{\"query\":\"晴天\"}"),
                new ToolCall("v-1", "video_search", "{\"query\":\"庆余年\",\"platform\":\"腾讯视频\"}"));
        fakeLlm.enqueueText("入口已给出。");
        JsonNode accepted = submitChat(openId, "找歌和剧", null);
        String sessionId = accepted.path("session_id").asText();
        assertThat(awaitFinished(sessionId, 1)).isEqualTo("end_turn");

        String toolFrames = streams.find(sessionId).frames().stream()
                .filter(frame -> "tool_finished".equals(frame.name()))
                .map(SessionChannel.Frame::json)
                .collect(Collectors.joining("\n"));
        assertThat(toolFrames)
                .contains("music_search").contains("jbsou.cn")
                .contains("video_search").contains("v.qq.com")
                .contains("官方搜索页")
                .contains("\"type\":\"search_results\"");
    }

    @Test
    void sessionDetailPagesFromLatestAndWalksBackwards() throws Exception {
        String openId = openId("paging");
        fakeLlm.enqueueText("done");
        String sessionId = submitChat(openId, "start", null).path("session_id").asText();
        awaitFinished(sessionId, 1);
        for (int i = 0; i < 120; i++) {
            transcript.append(sessionId, ChatMsg.user("m" + i));
        }

        // 尾页：消息 3..122 共 120 条，limit=50 取最后 50 条（seq 73..122）
        mockMvc.perform(get("/api/v1/sessions/" + sessionId)
                        .param("limit", "50")
                        .header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(50))
                .andExpect(jsonPath("$.next_before_seq").value(73))
                .andExpect(jsonPath("$.messages[0].text").value("m70"));

        // 更早一页：before_seq=73 → seq 23..72
        mockMvc.perform(get("/api/v1/sessions/" + sessionId)
                        .param("limit", "50")
                        .param("before_seq", "73")
                        .header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(50))
                .andExpect(jsonPath("$.next_before_seq").value(23))
                .andExpect(jsonPath("$.messages[0].text").value("m20"));

        // 最早一页：before_seq=23 → seq 1..22，没有更多
        mockMvc.perform(get("/api/v1/sessions/" + sessionId)
                        .param("limit", "50")
                        .param("before_seq", "23")
                        .header("Authorization", "Bearer " + openId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(22))
                .andExpect(jsonPath("$.next_before_seq").value(nullValue()));
    }

    private JsonNode submitChat(String openId, String message, String sessionId) throws Exception {
        return submitChat(openId, message, sessionId, new MockMultipartFile[0]);
    }

    private JsonNode submitChat(String openId, String message, String sessionId,
                                MockMultipartFile... files) throws Exception {
        String sid = sessionId;
        List<String> paths = new ArrayList<>();
        for (MockMultipartFile file : files) {
            MockMultipartHttpServletRequestBuilder up = multipart("/api/v1/uploads");
            up.header("Authorization", "Bearer " + openId);
            if (sid != null) {
                up.param("session_id", sid);
            }
            up.file(new MockMultipartFile("file", file.getOriginalFilename(),
                    file.getContentType(), file.getBytes()));
            MvcResult ur = mockMvc.perform(up).andExpect(status().isOk()).andReturn();
            JsonNode uj = mapper.readTree(ur.getResponse().getContentAsString());
            sid = uj.path("session_id").asText();
            paths.add(uj.path("path").asText());
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("message", message);
        if (sid != null) {
            body.put("session_id", sid);
        }
        body.set("uploads", mapper.valueToTree(paths));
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

    private String awaitFinished(String sessionId, int count) throws Exception {
        for (int i = 0; i < 300; i++) {
            SessionChannel channel = streams.find(sessionId);
            if (channel != null) {
                List<SessionChannel.Frame> finished = channel.frames().stream()
                        .filter(frame -> "run_finished".equals(frame.name())).toList();
                if (finished.size() >= count) {
                    return mapper.readTree(finished.get(finished.size() - 1).json())
                            .path("data").path("reason").asText();
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("run 未在时限内完成: " + sessionId);
    }

    private JsonNode awaitFrame(String sessionId, String name) throws Exception {
        for (int i = 0; i < 300; i++) {
            SessionChannel channel = streams.find(sessionId);
            if (channel != null) {
                for (SessionChannel.Frame frame : channel.frames()) {
                    if (name.equals(frame.name())) {
                        return mapper.readTree(frame.json()).path("data");
                    }
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("没有收到事件帧: " + name);
    }

    private static String openId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}