package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.reference.InMemoryToolResultStore;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** 列目录契约：默认三层、可收窄、条目上限截断、符号链接不跟随。 */
class ListDirToolTest {

    @TempDir
    Path temp;

    private final ObjectMapper mapper = new ObjectMapper();

    private PathWorkspace workspace() {
        return new PathWorkspace(new EonProperties(null, null, null, null, null, null, null, null,
                new EonProperties.Storage(temp.resolve("ws").toString(), null, null, true),
                null, null, null, null, null));
    }

    private ToolResult list(PathWorkspace workspace, String args, int maxEntries) {
        return new ListDirTool(mapper, maxEntries).execute(
                new ToolCall("call-1", "list_dir", args),
                new ToolContext("s", 1, workspace, new InMemoryToolResultStore(), null, null));
    }

    private void write(PathWorkspace workspace, String rel) throws Exception {
        Path file = workspace.resolveWritable("s", "download/" + rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "x", StandardCharsets.UTF_8);
    }

    @Test
    void expandsThreeLevelsByDefault() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "a.txt");
        write(workspace, "sub/b.md");
        write(workspace, "sub/deep/c.csv");
        write(workspace, "sub/deep/deeper/d.txt");

        ToolResult result = list(workspace, "{\"path\":\"download\"}", 1000);

        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .contains("[F] a.txt")
                .contains("[D] sub/")
                .contains("[D] deep/")
                .contains("[F] c.csv")
                .doesNotContain("d.txt"); // 第四层不展开
    }

    @Test
    void respectsDepthOne() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "a.txt");
        write(workspace, "sub/b.md");

        ToolResult result = list(workspace, "{\"path\":\"download\",\"depth\":1}", 1000);

        assertThat(result.output()).contains("[D] sub/").doesNotContain("b.md");
    }

    @Test
    void truncatesAtEntryLimit() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "a.txt");
        write(workspace, "b.txt");
        write(workspace, "c.txt");

        ToolResult result = list(workspace, "{\"path\":\"download\"}", 2);

        assertThat(result.output()).contains("条目超过上限 2");
    }

    @Test
    void doesNotFollowSymlink() throws Exception {
        PathWorkspace workspace = workspace();
        Path target = workspace.resolveWritable("s", "download/real/outside.txt");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "x", StandardCharsets.UTF_8);
        Path link = workspace.resolveWritable("s", "download/link");
        try {
            Files.createSymbolicLink(link, target.getParent());
        } catch (Exception e) {
            Assumptions.abort("当前环境不支持创建符号链接");
        }

        ToolResult result = list(workspace, "{\"path\":\"download\"}", 1000);

        assertThat(result.output()).contains("[L] link（符号链接，未跟随）");
        // real 下正常出现一次；若跟随链接，链接下会再列一次
        assertThat(result.output().split(Pattern.quote("outside.txt"), -1).length - 1)
                .isEqualTo(1);
    }

    @Test
    void rejectsFilePath() throws Exception {
        PathWorkspace workspace = workspace();
        write(workspace, "a.txt");

        ToolResult result = list(workspace, "{\"path\":\"download/a.txt\"}", 1000);

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("不是目录");
    }
}
