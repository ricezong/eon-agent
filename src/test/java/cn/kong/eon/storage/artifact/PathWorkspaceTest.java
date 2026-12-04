package cn.kong.eon.storage.artifact;

import cn.kong.eon.config.EonProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 双根契约：download/ 读写、upload/ 只读（宿主摄入除外）、显式前缀与越界拒绝。 */
class PathWorkspaceTest {

    @TempDir
    Path temp;

    private PathWorkspace workspace() {
        return new PathWorkspace(new EonProperties(null, null, null, null, null, null, null, null,
                new EonProperties.Storage(temp.resolve("ws").toString(), null, null, true),
                null, null, null, null, null));
    }

    @Test
    void dualRootResolveAndRelativize() throws Exception {
        PathWorkspace ws = workspace();
        Path ingest = ws.resolveIngest("s", "a.txt");
        Files.writeString(ingest, "input");
        Path out = ws.resolveWritable("s", "download/b.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, "output");

        assertThat(ws.resolve("s", "upload/a.txt")).isEqualTo(ingest);
        assertThat(ws.resolve("s", "download/b.txt")).isEqualTo(out);
        assertThat(ws.resolve("s", "upload")).isEqualTo(ws.uploadDir("s"));
        assertThat(ws.resolve("s", "download")).isEqualTo(ws.downloadDir("s"));
        assertThat(ws.relativize("s", ingest)).isEqualTo("upload/a.txt");
        assertThat(ws.relativize("s", out)).isEqualTo("download/b.txt");
        assertThat(ws.relativize("s", temp.resolve("outside.txt"))).isEqualTo("outside.txt");
    }

    @Test
    void uploadIsReadOnlyForToolsAndPrefixRequired() {
        PathWorkspace ws = workspace();
        assertThatThrownBy(() -> ws.resolveWritable("s", "upload/a.txt"))
                .hasMessageContaining("只读");
        assertThatThrownBy(() -> ws.resolveWritable("s", "b.txt"))
                .hasMessageContaining("download/");
        assertThatThrownBy(() -> ws.resolve("s", "b.txt"))
                .hasMessageContaining("前缀");
    }

    @Test
    void crossRootTraversalRejected() throws Exception {
        PathWorkspace ws = workspace();
        Files.writeString(ws.resolveIngest("s", "a.txt"), "input");
        assertThatThrownBy(() -> ws.resolve("s", "download/../upload/a.txt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ws.resolve("s", "upload/../state.json"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ws.resolveWritable("s", "download/../upload/a.txt"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}