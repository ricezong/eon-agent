package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.tool.JsonArgs;
import cn.kong.eon.tool.ToolViews;
import cn.kong.eon.tool.web.UrlPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

/**
 * 下载文件到 download/：SSRF 校验、大小上限、临时文件 + 原子改名、失败清理。
 */
public final class DownloadFileTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "url": {"type": "string", "format": "uri"},
                "path": {"type": "string", "description": "工作区相对保存路径（仅 download/ 前缀）"}
              },
              "required": ["url", "path"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final long maxBytes;
    private final Duration timeout;

    public DownloadFileTool(ObjectMapper mapper, HttpClient httpClient,
                            long maxBytes, Duration timeout) {
        this.mapper = mapper;
        this.httpClient = httpClient;
        this.maxBytes = maxBytes;
        this.timeout = timeout;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("download_file", "download_file",
                "把 URL 指向的文件下载到工作区 download/。",
                ToolKind.WRITE, SCHEMA, false, true);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return timeout;
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Path tmp = null;
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String rawUrl = JsonArgs.requiredText(args, "url");
            String path = JsonArgs.requiredText(args, "path");
            URI uri = UrlPolicy.validate(rawUrl);
            Path target = context.workspace().resolveWritable(context.sessionId(), path);
            Files.createDirectories(target.getParent());
            tmp = Files.createTempFile(target.getParent(), ".eon-download-", ".tmp");
            long total = 0;
            for (int redirect = 0; redirect <= 3; redirect++) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(uri)
                        .timeout(timeout)
                        .header("User-Agent", "Eon-Agent/1.0")
                        .GET()
                        .build();
                HttpResponse<InputStream> response = httpClient.send(request,
                        HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream input = response.body()) {
                    int status = response.statusCode();
                    if (status >= 300 && status < 400) {
                        String location = response.headers().firstValue("location").orElse(null);
                        if (location == null) {
                            return ToolResult.failure(call, "HTTP " + status);
                        }
                        uri = UrlPolicy.validate(uri.resolve(location).toString());
                        continue;
                    }
                    if (status != 200) {
                        return ToolResult.failure(call, "HTTP " + status);
                    }
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    try (var output = Files.newOutputStream(tmp)) {
                        while ((read = input.read(buffer)) >= 0) {
                            total += read;
                            if (total > maxBytes) {
                                return ToolResult.failure(call, "文件超过大小上限");
                            }
                            output.write(buffer, 0, read);
                        }
                    }
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                    tmp = null;
                    String rel = context.workspace().relativize(context.sessionId(), target);
                    return ToolResult.success(call, "已下载到 " + rel + "（" + total + " 字节）",
                            ToolViews.fileOutput(mapper, rel, target.getFileName().toString(), total,
                                    cn.kong.eon.file.MediaTypes.probe(target), "download"));
                }
            }
            return ToolResult.failure(call, "重定向次数超过限制");
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "下载失败: " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Exception ignored) {
                    // 半成品清理失败不覆盖主错误
                }
            }
        }
    }
}
