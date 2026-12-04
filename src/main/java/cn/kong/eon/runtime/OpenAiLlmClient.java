package cn.kong.eon.runtime;

import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.agent.engine.port.model.LlmCompletion;
import cn.kong.agent.engine.port.Cancellation;
import cn.kong.agent.engine.port.model.ContentBlockType;
import cn.kong.agent.engine.port.model.LlmPort;
import cn.kong.agent.engine.port.model.LlmPortException;
import cn.kong.agent.engine.port.model.LlmRequest;
import cn.kong.agent.engine.port.model.StreamCallbacks;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.eon.config.EonProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * OpenAI 兼容客户端：JDK HttpClient + SSE 解析，按六事件生命周期阻塞回调；支持 tool_calls 分片、thinking 与 usage。
 * 流式只在首字节前允许一次重试；已产生增量后失败不重试。同步 complete 供引擎摘要使用。
 */
@Component
public class OpenAiLlmClient implements LlmPort {

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmClient.class);
    private static final int MAX_ERROR_BODY = 4_000;
    private static final long STREAM_IDLE_MS = 120_000;
    private static final ScheduledExecutorService IDLE_WATCH =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "llm-stream-idle");
                t.setDaemon(true);
                return t;
            });

    private final EonProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final String endpoint;

    public OpenAiLlmClient(EonProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.llm().connectTimeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        String base = properties.llm().baseUrl().replaceAll("/+$", "");
        this.endpoint = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    @Override
    public void chat(LlmRequest request, StreamCallbacks callbacks) {
        // 取消广播订阅为传输动作：取消在途 future（响应头之前也生效）并关闭响应流（解阻塞 readLine）
        Cancellation cancellation = request.cancellation();
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicReference<InputStream> active = new AtomicReference<>();
        AtomicReference<CompletableFuture<?>> pending = new AtomicReference<>();
        cancellation.onCancel(() -> {
            cancelled.set(true);
            CompletableFuture<?> inFlight = pending.get();
            if (inFlight != null) {
                inFlight.cancel(true);
            }
            closeQuietly(active.get());
        });
        String bodyJson;
        try {
            bodyJson = requestBody(request.messages(), request.tools(), true);
        } catch (Exception e) {
            callbacks.onError(new LlmPortException("请求序列化失败: " + e.getMessage(), e));
            return;
        }
        if (cancelled.get()) {
            callbacks.onError(new LlmPortException("模型流被中断"));
            return;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            if (cancelled.get()) {
                callbacks.onError(new LlmPortException("模型流被中断"));
                return;
            }
            InputStream body = null;
            InputStream guarded = null;
            boolean started = false;
            ParseState state = null;
            try {
                HttpRequest httpRequest = HttpRequest.newBuilder()
                        .uri(URI.create(endpoint))
                        .header("Authorization", "Bearer " + properties.llm().apiKey())
                        .header("Content-Type", "application/json")
                        .header("Accept", "text/event-stream")
                        .timeout(Duration.ofSeconds(properties.llm().timeoutSeconds()))
                        .POST(HttpRequest.BodyPublishers.ofString(bodyJson))
                        .build();
                CompletableFuture<HttpResponse<InputStream>> future =
                        httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
                pending.set(future);
                if (cancelled.get()) { // 取消落在 sendAsync 与登记之间：补取消，避免等待响应头
                    future.cancel(true);
                }
                HttpResponse<InputStream> response;
                try {
                    response = future.get();
                } catch (CancellationException e) {
                    callbacks.onError(new LlmPortException("模型流被中断"));
                    return;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    future.cancel(true);
                    callbacks.onError(new LlmPortException("模型流被中断", e));
                    return;
                } catch (ExecutionException e) {
                    throw e.getCause() instanceof Exception cause ? cause : e;
                } finally {
                    pending.set(null);
                }
                body = response.body();
                if (response.statusCode() / 100 != 2) {
                    String error = truncate(readAll(body));
                    body = null;
                    if (attempt == 0 && retryable(response.statusCode())) {
                        log.warn("模型流 HTTP {}，首字节前重试一次", response.statusCode());
                        sleepBeforeRetry();
                        continue;
                    }
                    callbacks.onError(httpError(response.statusCode(), error));
                    return;
                }
                state = new ParseState(callbacks);
                guarded = new IdleGuardStream(body);
                active.set(guarded);
                if (cancelled.get()) { // 取消落在注册与赋值之间：补一次关闭，避免继续读整条流
                    closeQuietly(guarded);
                }
                started = parse(guarded, state);
                closeQuietly(guarded);
                active.set(null);
                guarded = null;
                body = null;
                if (cancelled.get()) {
                    finishCancelled(state, callbacks, null); // 有输出则按正常结束收尾，无输出报中断
                    return;
                }
                if (state.error != null) {
                    if (attempt == 0 && !started) {
                        log.warn("模型流首字节前失败，重试一次: {}", state.error.getMessage());
                        sleepBeforeRetry();
                        continue;
                    }
                    callbacks.onError(state.error);
                    return;
                }
                state.finish(true);
                return;
            } catch (Exception e) {
                closeQuietly(guarded);
                closeQuietly(body);
                active.set(null);
                if (cancelled.get()) {
                    finishCancelled(state, callbacks, e);
                    return;
                }
                if (attempt == 0 && !started && e instanceof IOException) {
                    log.warn("模型流首字节前异常，重试一次: {}", e.getMessage());
                    sleepBeforeRetry();
                    continue;
                }
                callbacks.onError(new LlmPortException("模型流失败: " + e.getMessage(), e));
                return;
            }
        }
    }

    /** 取消收尾：已产生内容则闭合块并按正常结束落账半截回复，没有任何输出时按中断上报。 */
    private static void finishCancelled(ParseState state, StreamCallbacks callbacks, Exception cause) {
        if (state != null && state.started()) {
            state.finish(false); // 取消不 flush 半截工具调用，只收已产生的文本/思考
        } else {
            callbacks.onError(new LlmPortException("模型流被中断", cause));
        }
    }

    /** 流空闲看门狗：请求 timeout 只约束响应头；body 读取若超过 120s 无字节（provider 中途停滞）主动断流，使 run 有界终止。 */
    private final class IdleGuardStream extends InputStream {
        private final InputStream delegate;
        private final AtomicLong lastRead = new AtomicLong(System.currentTimeMillis());
        private final ScheduledFuture<?> watch;

        IdleGuardStream(InputStream delegate) {
            this.delegate = delegate;
            this.watch = IDLE_WATCH.scheduleAtFixedRate(() -> {
                if (System.currentTimeMillis() - lastRead.get() > STREAM_IDLE_MS) {
                    log.warn("模型流空闲超 {}ms，主动断流", STREAM_IDLE_MS);
                    closeQuietly(this);
                }
            }, 10, 10, TimeUnit.SECONDS);
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            lastRead.set(System.currentTimeMillis());
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            lastRead.set(System.currentTimeMillis());
            return n;
        }

        @Override
        public void close() throws IOException {
            watch.cancel(false);
            delegate.close();
        }
    }

    @Override
    public LlmCompletion complete(List<ChatMsg> messages, Cancellation cancellation) {
        try {
            String body = requestBody(messages, List.of(), false);
            HttpRequest httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Authorization", "Bearer " + properties.llm().apiKey())
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(properties.llm().timeoutSeconds()))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            CompletableFuture<HttpResponse<String>> future =
                    httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString());
            cancellation.onCancel(() -> future.cancel(true));
            HttpResponse<String> response;
            try {
                response = future.get();
            } catch (CancellationException e) {
                throw new LlmPortException("模型同步调用已取消");
            } catch (ExecutionException e) {
                throw new LlmPortException("模型同步调用失败: " + e.getCause());
            }
            if (response.statusCode() / 100 != 2) {
                throw httpError(response.statusCode(), truncate(response.body()));
            }
            JsonNode root = mapper.readTree(response.body());
            JsonNode message = root.path("choices").path(0).path("message");
            String text = message.path("content").isTextual() ? message.path("content").asText() : "";
            JsonNode usage = root.path("usage");
            LlmUsage llmUsage = usage.isMissingNode() || usage.isNull() ? LlmUsage.ZERO
                    : new LlmUsage(usage.path("prompt_tokens").asLong(0), usage.path("completion_tokens").asLong(0));
            return new LlmCompletion(text, llmUsage);
        } catch (LlmPortException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmPortException("模型同步调用被中断", e);
        } catch (Exception e) {
            throw new LlmPortException("模型同步调用失败: " + e.getMessage(), e);
        }
    }

    private boolean parse(InputStream body, ParseState state) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith(":") || !line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if ("[DONE]".equals(data)) {
                    break;
                }
                JsonNode chunk = mapper.readTree(data);
                if (chunk.has("error")) {
                    state.error = new LlmPortException("模型错误: " + chunk.path("error").toString());
                    return state.messageStarted;
                }
                JsonNode usage = chunk.path("usage");
                if (!usage.isMissingNode() && !usage.isNull()) {
                    state.usage = new LlmUsage(usage.path("prompt_tokens").asLong(0),
                            usage.path("completion_tokens").asLong(0));
                }
                JsonNode choices = chunk.path("choices");
                if (!choices.isArray() || choices.isEmpty()) {
                    continue;
                }
                JsonNode choice = choices.get(0);
                JsonNode delta = choice.path("delta");
                String content = textOf(delta, "content");
                if (content != null && !content.isEmpty()) {
                    state.emitText(content);
                }
                String thinking = textOf(delta, "reasoning_content", "reasoning");
                if (thinking != null && !thinking.isEmpty()) {
                    state.emitThinking(thinking);
                }
                JsonNode toolCalls = delta.path("tool_calls");
                if (toolCalls.isArray()) {
                    for (JsonNode fragment : toolCalls) {
                        state.emitTool(fragment.path("index").asInt(0), textOf(fragment, "id"),
                                fragment.path("function").path("name").asText(null),
                                fragment.path("function").path("arguments").asText(null));
                    }
                }
                String finish = choice.path("finish_reason").asText(null);
                if (finish != null) {
                    state.finishReason = finish;
                }
            }
        }
        return state.messageStarted;
    }

    private final class ParseState {

        private final StreamCallbacks callbacks;
        private final Map<Integer, ToolFragment> tools = new LinkedHashMap<>();
        private LlmUsage usage;
        private String finishReason;
        private LlmPortException error;
        private boolean messageStarted;
        private int nextBlockIndex;
        private int activeTextIndex = -1;
        private ContentBlockType activeTextType;

        private ParseState(StreamCallbacks callbacks) {
            this.callbacks = callbacks;
        }

        private void emitText(String delta) {
            startMessage();
            if (activeTextType != ContentBlockType.TEXT) {
                closeActiveText();
                activeTextIndex = nextBlockIndex++;
                activeTextType = ContentBlockType.TEXT;
                callbacks.onContentBlockStart(activeTextIndex, ContentBlockType.TEXT, null, null);
            }
            callbacks.onTextDelta(delta);
        }

        private void emitThinking(String delta) {
            startMessage();
            if (activeTextType != ContentBlockType.THINKING) {
                closeActiveText();
                activeTextIndex = nextBlockIndex++;
                activeTextType = ContentBlockType.THINKING;
                callbacks.onContentBlockStart(activeTextIndex, ContentBlockType.THINKING, null, null);
            }
            callbacks.onThinkingDelta(delta);
        }

        /**
         * 工具分片缓冲到流末，按上游 index 顺序发出完整块；
         * 首次拿到 id/name 时先发一个轻量 tool_preparing，供前端显示“参数生成中”。
         */
        private void emitTool(int toolIndex, String id, String name, String args) {
            startMessage();
            ToolFragment fragment = tools.computeIfAbsent(toolIndex, ToolFragment::new);
            if (id != null && !id.isBlank()) {
                fragment.id = id;
            }
            if (name != null && !name.isBlank()) {
                fragment.name = name;
            }
            if (!fragment.preparingNotified && fragment.id != null && fragment.name != null) {
                fragment.preparingNotified = true;
                callbacks.onToolPreparing(fragment.id, fragment.name);
            }
            if (args != null && !args.isEmpty()) {
                fragment.pending.append(args);
            }
        }

        private void emitBufferedTools() {
            List<ToolFragment> complete = tools.values().stream()
                    .filter(f -> f.id != null && f.name != null)
                    .sorted(Comparator.comparingInt(f -> f.index))
                    .toList();
            for (ToolFragment fragment : complete) {
                int blockIndex = nextBlockIndex++;
                callbacks.onContentBlockStart(blockIndex, ContentBlockType.TOOL_USE, fragment.id, fragment.name);
                if (fragment.pending.length() > 0) {
                    callbacks.onInputJsonDelta(fragment.id, fragment.pending.toString());
                }
                callbacks.onContentBlockStop(blockIndex);
                fragment.pending.setLength(0);
            }
        }

        private void finish(boolean includeTools) {
            startMessage();
            closeActiveText();
            if (includeTools) {
                emitBufferedTools();
            }
            boolean anyTool = includeTools && tools.values().stream()
                    .anyMatch(f -> f.id != null && f.name != null);
            String reason = finishReason == null
                    ? (anyTool ? "tool_use" : "end_turn") : stopReason(finishReason);
            callbacks.onMessageDelta(reason, usage == null ? LlmUsage.ZERO : usage);
            callbacks.onMessageStop();
        }

        private void startMessage() {
            if (!messageStarted) {
                messageStarted = true;
                callbacks.onMessageStart();
            }
        }

        /** 是否已开始产出消息：取消收尾时据此判断有无半截内容可入账。 */
        private boolean started() {
            return messageStarted;
        }

        private void closeActiveText() {
            if (activeTextIndex < 0) {
                return;
            }
            callbacks.onContentBlockStop(activeTextIndex);
            activeTextIndex = -1;
            activeTextType = null;
        }
    }

    private static final class ToolFragment {
        private final int index;
        private String id;
        private String name;
        /** 是否已发过 tool_preparing，避免同一工具重复提示。 */
        private boolean preparingNotified;
        /** 完整参数分片；消息结束、块发出前一直保留。 */
        private final StringBuilder pending = new StringBuilder();

        private ToolFragment(int index) {
            this.index = index;
        }
    }

    private String requestBody(List<ChatMsg> messages, List<ToolDescriptor> tools, boolean stream)
            throws Exception {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", properties.llm().model());
        body.put("temperature", properties.llm().temperature());
        body.put("max_tokens", properties.llm().maxOutputTokens());
        body.put("stream", stream);
        if (stream) {
            body.putObject("stream_options").put("include_usage", true);
        }
        ArrayNode messageArray = body.putArray("messages");
        long[] imageBudget = {properties.attachments().requestImageMaxMb() * 1024L * 1024L};
        for (ChatMsg message : messages) {
            messageArray.add(messageJson(message, imageBudget));
        }
        if (!tools.isEmpty()) {
            ArrayNode toolArray = body.putArray("tools");
            for (ToolDescriptor tool : tools) {
                ObjectNode item = toolArray.addObject();
                item.put("type", "function");
                ObjectNode function = item.putObject("function");
                function.put("name", tool.name());
                function.put("description", tool.description());
                function.set("parameters", mapper.readTree(tool.parameterSchema()));
            }
        }
        return mapper.writeValueAsString(body);
    }

    private ObjectNode messageJson(ChatMsg message, long[] imageBudget) {
        ObjectNode node = mapper.createObjectNode();
        switch (message.role()) {
            case SYSTEM -> node.put("role", "system").put("content", nullSafe(message.text()));
            case USER -> {
                node.put("role", "user");
                List<ContentRef> refs = message.content();
                String text = userText(message.text(), refs);
                boolean hasImage = refs.stream().anyMatch(r -> r.kind() == ContentKind.IMAGE);
                if (!hasImage) {
                    // 无图片：纯文本＋附件清单；非图片字节不编码，模型据清单路径调用工具取用
                    node.put("content", text);
                } else {
                    // 多模态 content 数组：文本块＋图片块；读文件失败/超字节上限跳过该图并文本注明
                    ArrayNode content = node.putArray("content");
                    if (!text.isBlank()) {
                        content.addObject().put("type", "text").put("text", text);
                    }
                    for (ContentRef ref : refs) {
                        if (ref.kind() != ContentKind.IMAGE) {
                            continue; // 非图片字节不编码，路径已由附件清单交代
                        }
                        byte[] data = null;
                        String note = null;
                        try {
                            data = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(ref.path()));
                        } catch (Exception e) {
                            note = "[图片不可读，已跳过: " + referencePath(ref.path()) + "]";
                        }
                        if (data != null) {
                            if (data.length > imageBudget[0]) {
                                data = null;
                                note = "[图片已跳过：超出请求字节上限]";
                            } else {
                                imageBudget[0] -= data.length;
                            }
                        }
                        if (data != null) {
                            content.addObject().put("type", "image_url")
                                    .putObject("image_url")
                                    .put("url", "data:" + ref.mediaType() + ";base64,"
                                            + java.util.Base64.getEncoder().encodeToString(data));
                        } else {
                            content.addObject().put("type", "text").put("text", note);
                        }
                    }
                }
            }
            case ASSISTANT -> {
                node.put("role", "assistant");
                if (message.text() == null || message.text().isEmpty()) {
                    node.putNull("content");
                } else {
                    node.put("content", message.text());
                }
                if (!message.toolCalls().isEmpty()) {
                    ArrayNode calls = node.putArray("tool_calls");
                    for (var call : message.toolCalls()) {
                        ObjectNode item = calls.addObject();
                        item.put("id", call.id());
                        item.put("type", "function");
                        item.putObject("function").put("name", call.name())
                                .put("arguments", call.argumentsJson());
                    }
                }
            }
            case TOOL -> node.put("role", "tool")
                    .put("tool_call_id", message.toolCallId())
                    .put("content", nullSafe(message.text()));
        }
        return node;
    }

    private static LlmPortException httpError(int status, String body) {
        String message = "模型 HTTP " + status + ": " + body;
        if ((status == 400 || status == 422) && isContextLength(body)) {
            message = "context_length exceeded: " + message;
        }
        return new LlmPortException(message);
    }

    private static boolean retryable(int status) {
        return status == 429 || status == 408 || status >= 500;
    }

    private static String stopReason(String raw) {
        return switch (raw) {
            case "stop" -> "end_turn";
            case "tool_calls" -> "tool_use";
            case "length" -> "max_tokens";
            case "content_filter" -> "refusal";
            default -> "end_turn";
        };
    }

    private static boolean isContextLength(String body) {
        String text = body == null ? "" : body.toLowerCase(Locale.ROOT);
        return (text.contains("context") && (text.contains("length")
                || text.contains("too long") || text.contains("maximum")))
                || text.contains("prompt is too long");
    }

    private static String textOf(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode value = node.path(name);
            if (value.isTextual() && !value.asText().isEmpty()) {
                return value.asText();
            }
        }
        return null;
    }

    /** 用户消息正文：原始文字＋附件清单，无附件时原样返回文字。 */
    static String userText(String text, List<ContentRef> refs) {
        String body = nullSafe(text);
        String manifest = attachmentManifest(refs);
        if (manifest.isEmpty()) {
            return body;
        }
        return body.isBlank() ? manifest : body + "\n\n" + manifest;
    }

    /**
     * 附件清单：除图片外的字节不编码进请求，用一行文字交代工作区相对路径、类别与大小，
     * 模型据此调用 read_file / unzip_file；只发附件不发文字时消息因此不为空。
     */
    static String attachmentManifest(List<ContentRef> refs) {
        StringBuilder out = new StringBuilder();
        for (ContentRef ref : refs) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("[附件] ").append(referencePath(ref.path()))
                    .append("（").append(kindLabel(ref.kind()))
                    .append("，").append(formatSize(ref.sizeBytes())).append("）");
        }
        return out.toString();
    }

    /** 内容引用的工作区相对路径：截取 upload/ 或 download/ 起的部分，识别不到时只留文件名。 */
    static String referencePath(String absolute) {
        String normalized = absolute.replace('\\', '/');
        for (String root : new String[]{"upload/", "download/"}) {
            if (normalized.startsWith(root)) {
                return normalized;
            }
            int index = normalized.lastIndexOf("/" + root);
            if (index >= 0) {
                return root + normalized.substring(index + root.length() + 1);
            }
        }
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    private static String kindLabel(ContentKind kind) {
        return switch (kind) {
            case IMAGE -> "图片";
            case AUDIO -> "音频";
            case VIDEO -> "视频";
            case DOCUMENT -> "文档";
            case FILE -> "文件";
        };
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " 字节";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= MAX_ERROR_BODY ? value : value.substring(0, MAX_ERROR_BODY);
    }

    private static String readAll(InputStream stream) {
        try (InputStream input = stream) {
            return new String(input.readNBytes(MAX_ERROR_BODY), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // 取消路径不阻塞
            }
        }
    }

    private static void sleepBeforeRetry() {
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}