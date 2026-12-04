package cn.kong.eon.runtime;

import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.agent.engine.port.Cancellation;
import cn.kong.agent.engine.port.model.ContentBlockType;
import cn.kong.agent.engine.port.model.LlmReply;
import cn.kong.agent.engine.port.model.LlmRequest;
import cn.kong.agent.engine.port.model.ReplyAggregator;
import cn.kong.agent.engine.port.model.StreamCallbacks;
import cn.kong.eon.config.EonProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** 工具参数在流末按上游 index 顺序发出；首次识别工具时先发 tool_preparing 供前端显示生成中。 */
class OpenAiLlmClientStreamTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private String stubBody = stream();
    private String lastRequestBody;

    @BeforeEach
    void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastRequestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] bytes = stubBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    @Test
    void userImagesSerializedAsContentArray() throws Exception {
        Path img = Files.createTempFile("eon-img", ".png");
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", img.toFile());
        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);

        new OpenAiLlmClient(properties, mapper)
                .chat(new LlmRequest(List.of(ChatMsg.user("look", List.of(ContentRef.image(img.toString(), "image/png")))), List.of(), new Cancellation()), new Recorder());

        JsonNode content = mapper.readTree(lastRequestBody).path("messages").get(0).path("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content.get(0).path("type").asText()).isEqualTo("text");
        assertThat(content.get(1).path("type").asText()).isEqualTo("image_url");
        assertThat(content.get(1).path("image_url").path("url").asText()).startsWith("data:image/png;base64,");
    }

    @Test
    void unreadableImageSkippedWithNote() throws Exception {
        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);

        new OpenAiLlmClient(properties, mapper)
                .chat(new LlmRequest(List.of(ChatMsg.user("look",
                        List.of(ContentRef.image("/nonexistent/eon-missing.png", "image/png")))), List.of(), new Cancellation()), new Recorder());

        JsonNode content = mapper.readTree(lastRequestBody).path("messages").get(0).path("content");
        assertThat(content.get(1).path("type").asText()).isEqualTo("text");
        assertThat(content.get(1).path("text").asText()).contains("图片不可读"); // 跳过须注明，不得静默
    }

    @Test
    void emitsToolCallsAtStreamEndInIndexOrder() {
        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        Recorder recorder = new Recorder();

        new OpenAiLlmClient(properties, mapper)
                .chat(new LlmRequest(List.of(ChatMsg.user("hi")), List.of(), new Cancellation()), recorder);

        // 参数不再逐片转发：流末每个调用发一份完整参数。
        assertThat(recorder.jsonDeltas).containsExactly("{\"path\":\"a.txt\"}", "{\"path\":\"b\"}");
        int textStop = recorder.events.indexOf("block_stop");
        int firstToolStart = recorder.events.indexOf("block_start:TOOL_USE:1");
        assertThat(textStop).isPositive();
        assertThat(firstToolStart).isGreaterThan(textStop);
        assertThat(recorder.events).contains("block_start:TOOL_USE:2");
        assertThat(recorder.events).contains("tool_preparing:write_file", "tool_preparing:read_file");
        assertThat(recorder.events.indexOf("tool_preparing:write_file"))
                .isLessThan(firstToolStart);
        assertThat(recorder.events.lastIndexOf("block_stop"))
                .isLessThan(recorder.events.indexOf("message_delta"));

        // 块索引连续、按调用顺序，聚合器能正常收尾。
        assertThat(recorder.blockIndexes).containsExactly(0, 1, 2);
        LlmReply reply = recorder.aggregator.reply();
        assertThat(reply).isNotNull();
        assertThat(reply.text()).isEqualTo("我来写入");
        assertThat(reply.toolCalls()).hasSize(2);
        assertThat(reply.toolCalls().get(0).argumentsJson()).isEqualTo("{\"path\":\"a.txt\"}");
        assertThat(reply.toolCalls().get(1).argumentsJson()).isEqualTo("{\"path\":\"b\"}");
    }

    @Test
    void buffersInterleavedToolFragmentsAndEmitsSequentially() {
        stubBody = String.join("",
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"id\":\"call_b\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"a.txt\\\"}\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"function\":{\"arguments\":\"\\\"b\\\"}\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}"),
                "data: [DONE]\n\n");
        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        Recorder recorder = new Recorder();

        new OpenAiLlmClient(properties, mapper)
                .chat(new LlmRequest(List.of(ChatMsg.user("hi")), List.of(), new Cancellation()), recorder);

        assertThat(recorder.events).doesNotContain("error");
        assertThat(recorder.blockIndexes).containsExactly(0, 1);
        assertThat(recorder.events).contains("block_start:TOOL_USE:0", "block_start:TOOL_USE:1");
        LlmReply reply = recorder.aggregator.reply();
        assertThat(reply).isNotNull();
        assertThat(reply.toolCalls()).hasSize(2);
        assertThat(reply.toolCalls().get(0).name()).isEqualTo("write_file");
        assertThat(reply.toolCalls().get(0).argumentsJson()).isEqualTo("{\"path\":\"a.txt\"}");
        assertThat(reply.toolCalls().get(1).name()).isEqualTo("read_file");
        assertThat(reply.toolCalls().get(1).argumentsJson()).isEqualTo("{\"path\":\"b\"}");
    }

    @Test
    void emitsBufferedToolsAfterLateText() {
        stubBody = String.join("",
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"content\":\"补充说明\"},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}"),
                "data: [DONE]\n\n");
        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        Recorder recorder = new Recorder();

        new OpenAiLlmClient(properties, mapper)
                .chat(new LlmRequest(List.of(ChatMsg.user("hi")), List.of(), new Cancellation()), recorder);

        // 文本先到、工具分片缓冲；流末文本块闭合后按顺序发工具块，聚合器不报乱序。
        assertThat(recorder.events).doesNotContain("error");
        assertThat(recorder.events.indexOf("block_start:TEXT:0"))
                .isLessThan(recorder.events.indexOf("block_start:TOOL_USE:1"));
        LlmReply reply = recorder.aggregator.reply();
        assertThat(reply.text()).isEqualTo("补充说明");
        assertThat(reply.toolCalls()).hasSize(1);
        assertThat(reply.toolCalls().get(0).argumentsJson()).isEqualTo("{\"path\":\"a.txt\"}");
    }

    @Test
    void cancellationDropsBufferedToolCalls() throws Exception {
        CountDownLatch sent = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            String body = data("{\"choices\":[{\"delta\":{\"content\":\"半截\"},\"finish_reason\":null}]}")
                    + data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}}]},\"finish_reason\":null}]}");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.getResponseBody().flush();
            sent.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        OpenAiLlmClient client = new OpenAiLlmClient(properties, mapper);
        Cancellation token = new Cancellation();
        Recorder recorder = new Recorder();
        Thread run = new Thread(() ->
                client.chat(new LlmRequest(List.of(ChatMsg.user("hi")), List.of(), token), recorder));
        run.start();
        assertThat(sent.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(recorder.deltaSeen().await(5, TimeUnit.SECONDS)).isTrue();
        token.cancel();
        run.join(5_000);
        release.countDown();
        assertThat(run.isAlive()).isFalse();
        assertThat(recorder.reply().text()).isEqualTo("半截");
        assertThat(recorder.reply().toolCalls()).isEmpty(); // 取消不落半截工具调用
        assertThat(recorder.events()).doesNotContain("block_start:TOOL_USE:1");
    }

    @Test
    void cancellationClosesStreamAndFinishesWithPartialText() throws Exception {
        CountDownLatch sent = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            String body = data("{\"choices\":[{\"delta\":{\"content\":\"半截\"},\"finish_reason\":null}]}")
                    + data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.getResponseBody().flush();
            sent.countDown();
            try {
                release.await(5, TimeUnit.SECONDS); // 保持连接，等待调用方取消
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        OpenAiLlmClient client = new OpenAiLlmClient(properties, mapper);
        Cancellation token = new Cancellation();
        Recorder recorder = new Recorder();
        Thread run = new Thread(() ->
                client.chat(new LlmRequest(List.of(ChatMsg.user("hi")), List.of(), token), recorder));
        run.start();
        assertThat(sent.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(recorder.deltaSeen().await(5, TimeUnit.SECONDS)).isTrue(); // 已收到首段增量再取消
        token.cancel(); // 关闭响应流：读循环解阻塞
        run.join(5_000);
        release.countDown();
        assertThat(run.isAlive()).isFalse();
        assertThat(recorder.events()).contains("message_stop"); // 取消按正常结束收尾
        assertThat(recorder.reply().text()).isEqualTo("半截"); // 已生成内容保留
    }

    @Test
    void cancellationBeforeHeadersAbortsWithoutWaitingForTimeout() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        server.removeContext("/");
        server.createContext("/", exchange -> {
            entered.countDown();
            try {
                Thread.sleep(1_000); // 响应头之前取消，不等模型超时
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        EonProperties.Llm llm = new EonProperties.Llm(baseUrl, "key", "model", 0, 0, 0, 0);
        EonProperties properties = new EonProperties(llm, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        OpenAiLlmClient client = new OpenAiLlmClient(properties, mapper);
        Cancellation token = new Cancellation();
        Recorder recorder = new Recorder();
        Thread run = new Thread(() ->
                client.chat(new LlmRequest(List.of(ChatMsg.user("hi")), List.of(), token), recorder));
        run.start();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        long startedAt = System.nanoTime();
        token.cancel();
        run.join(2_000);
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;
        assertThat(run.isAlive()).isFalse();
        assertThat(elapsedMillis).isLessThan(800); // sendAsync 被取消，而不是等响应头
        assertThat(recorder.events()).contains("error"); // 无输出：按中断上报
    }

    private static String stream() {
        return String.join("",
                data("{\"choices\":[{\"delta\":{\"content\":\"我来\"},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"content\":\"写入\"},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"write_file\",\"arguments\":\"\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"path\\\":\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"a.txt\\\"}\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"id\":\"call_b\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":1,\"function\":{\"arguments\":\"{\\\"path\\\":\\\"b\\\"}\"}}]},\"finish_reason\":null}]}"),
                data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}"),
                "data: [DONE]\n\n");
    }

    private static String data(String json) {
        return "data: " + json + "\n\n";
    }

    private static final class Recorder implements StreamCallbacks {

        private final ReplyAggregator aggregator = new ReplyAggregator();
        private final List<String> events = new ArrayList<>();
        private final List<String> jsonDeltas = new ArrayList<>();
        private final List<Integer> blockIndexes = new ArrayList<>();
        private final CountDownLatch deltaSeen = new CountDownLatch(1);

        @Override
        public void onMessageStart() {
            events.add("message_start");
            aggregator.onMessageStart();
        }

        @Override
        public void onContentBlockStart(int index, ContentBlockType type, String toolCallId, String toolName) {
            events.add("block_start:" + type + ":" + index);
            blockIndexes.add(index);
            aggregator.onContentBlockStart(index, type, toolCallId, toolName);
        }

        @Override
        public void onTextDelta(String delta) {
            events.add("text_delta");
            deltaSeen.countDown();
            aggregator.onTextDelta(delta);
        }

        @Override
        public void onThinkingDelta(String delta) {
            events.add("thinking_delta");
            aggregator.onThinkingDelta(delta);
        }

        @Override
        public void onInputJsonDelta(String toolCallId, String delta) {
            events.add("input_json_delta");
            jsonDeltas.add(delta);
            aggregator.onInputJsonDelta(toolCallId, delta);
        }

        @Override
        public void onContentBlockStop(int index) {
            events.add("block_stop");
            aggregator.onContentBlockStop(index);
        }

        @Override
        public void onToolPreparing(String toolCallId, String toolName) {
            events.add("tool_preparing:" + toolName);
        }

        @Override
        public void onMessageDelta(String stopReason, LlmUsage usage) {
            events.add("message_delta");
            aggregator.onMessageDelta(stopReason, usage);
        }

        @Override
        public void onMessageStop() {
            events.add("message_stop");
            aggregator.onMessageStop();
        }

        @Override
        public void onError(cn.kong.agent.engine.port.model.LlmPortException error) {
            events.add("error");
            aggregator.onError(error);
        }

        List<String> events() {
            return events;
        }

        CountDownLatch deltaSeen() {
            return deltaSeen;
        }

        LlmReply reply() {
            return aggregator.reply();
        }
    }
}
