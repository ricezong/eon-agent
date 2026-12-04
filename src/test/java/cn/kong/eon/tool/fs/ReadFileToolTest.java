package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.store.ToolResultStorePort.ToolResultRef;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.reference.InMemoryToolResultStore;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** 读取契约：文本后缀放行、图片与压缩包给替代提示、无后缀按文本、非 UTF-8 明确报错。 */
class ReadFileToolTest {

    @TempDir
    Path temp;

    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryToolResultStore results = new InMemoryToolResultStore();

    private PathWorkspace workspace() {
        return new PathWorkspace(new EonProperties(null, null, null, null, null, null, null, null,
                new EonProperties.Storage(temp.resolve("ws").toString(), null, null, true),
                null, null, null, null, null));
    }

    private ToolResult read(PathWorkspace workspace, String args) {
        return new ReadFileTool(mapper, 1024 * 1024)
                .execute(new ToolCall("call-1", "read_file", args), context(workspace));
    }

    private ToolContext context(PathWorkspace workspace) {
        return new ToolContext("s", 1, workspace, results, null, null);
    }

    private Path write(PathWorkspace workspace, String rel, byte[] bytes) throws Exception {
        Path file = workspace.resolveWritable("s", "download/" + rel);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
        return file;
    }

    @Test
    void readsTextWithLineNumbers() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "notes.md", "# 标题\n正文".getBytes(StandardCharsets.UTF_8));

        ToolResult result = read(workspace, "{\"path\":\"download/notes.md\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("1 | # 标题").contains("2 | 正文");
    }

    @Test
    void readsFileWithoutSuffix() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "README", "说明".getBytes(StandardCharsets.UTF_8));

        assertThat(read(workspace, "{\"path\":\"download/README\"}").success()).isTrue();
    }

    @Test
    void readsDotFileAsText() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, ".gitignore", "target/".getBytes(StandardCharsets.UTF_8));

        assertThat(read(workspace, "{\"path\":\"download/.gitignore\"}").success()).isTrue();
    }

    @Test
    void allowsUppercaseSuffix() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "NOTES.MD", "hello".getBytes(StandardCharsets.UTF_8));

        assertThat(read(workspace, "{\"path\":\"download/NOTES.MD\"}").success()).isTrue();
    }

    @Test
    void rejectsImageWithVisibleHint() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "chart.png", new byte[]{(byte) 0x89, 'P', 'N', 'G'});

        ToolResult result = read(workspace, "{\"path\":\"download/chart.png\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("图片已在消息中直接可见");
    }

    @Test
    void rejectsArchiveWithUnzipHint() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "data.zip", new byte[]{'P', 'K', 3, 4});

        ToolResult result = read(workspace, "{\"path\":\"download/data.zip\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("unzip_file");
    }

    @Test
    void rejectsUnknownSuffix() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "blob.bin", new byte[]{0, 1, 2});

        ToolResult result = read(workspace, "{\"path\":\"download/blob.bin\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("仅支持文本文件").contains(".bin");
    }

    @Test
    void reportsNonUtf8Content() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "gbk.txt", "中文".getBytes(Charset.forName("GBK")));

        ToolResult result = read(workspace, "{\"path\":\"download/gbk.txt\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("不是 UTF-8 编码");
    }

    @Test
    void toolResultRefSkipsSuffixCheck() {
        PathWorkspace workspace = workspace();
        ToolResultRef ref = results.spill("s", "web_fetch", "抓取到的正文", 1);

        ToolResult result = read(workspace, "{\"path\":\"tool_result://" + ref.refId() + "\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("抓取到的正文");
    }
}
