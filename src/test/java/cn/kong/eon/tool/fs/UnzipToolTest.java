package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** 解压契约：正常落盘、路径穿越与链接防护、编码回退、只列条目、目标越界。 */
class UnzipToolTest {

    @TempDir
    Path temp;

    private final ObjectMapper mapper = new ObjectMapper();

    private PathWorkspace workspace() {
        return new PathWorkspace(new EonProperties(null, null, null, null, null, null, null, null,
                new EonProperties.Storage(temp.resolve("ws").toString(), null, null, true),
                null, null, null, null, null));
    }

    private ToolContext context(PathWorkspace workspace) {
        return new ToolContext("s", 1, workspace, null, null, null);
    }

    private ToolResult unzip(PathWorkspace workspace, String args) {
        return new UnzipTool(mapper).execute(new ToolCall("call-1", "unzip_file", args), context(workspace));
    }

    @Test
    void extractsZipIntoDefaultDirectory() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/bundle.zip");
        Files.createDirectories(zip.getParent());
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("a.txt", "A");
        entries.put("sub/b.md", "# B");
        writeZip(zip, entries);

        ToolResult result = unzip(workspace, "{\"path\":\"download/bundle.zip\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("已解压 2 个文件").contains("download/bundle");
        assertThat(Files.readString(workspace.resolve("s", "download/bundle/a.txt"))).isEqualTo("A");
        assertThat(Files.readString(workspace.resolve("s", "download/bundle/sub/b.md"))).isEqualTo("# B");
        assertThat(result.toolView()).contains("file_output").contains("inode/directory").contains("extract");
    }

    @Test
    void rejectsZipSlipAndCleansCreatedDirectory() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/evil.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("../escape.txt", "x"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/evil.zip\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("越界");
        assertThat(Files.exists(workspace.downloadDir("s").resolve("escape.txt"))).isFalse();
        assertThat(Files.exists(workspace.downloadDir("s").resolve("evil"))).isFalse();
    }

    @Test
    void rejectsAbsoluteEntry() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/abs.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("/abs.txt", "x"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/abs.zip\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("越界");
    }

    @Test
    void skipsSymbolicLinkEntry() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/link.zip");
        Files.createDirectories(zip.getParent());
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip)) {
            ZipArchiveEntry link = new ZipArchiveEntry("link");
            link.setUnixMode(0120777);
            out.putArchiveEntry(link);
            out.write("target".getBytes(StandardCharsets.UTF_8));
            out.closeArchiveEntry();
            ZipArchiveEntry file = new ZipArchiveEntry("real.txt");
            out.putArchiveEntry(file);
            out.write("R".getBytes(StandardCharsets.UTF_8));
            out.closeArchiveEntry();
        }

        ToolResult result = unzip(workspace, "{\"path\":\"download/link.zip\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("跳过 1 个条目");
        assertThat(Files.exists(workspace.downloadDir("s").resolve("link/link"))).isFalse();
        assertThat(Files.readString(workspace.downloadDir("s").resolve("link/real.txt"))).isEqualTo("R");
    }

    @Test
    void rejectsEncryptedEntry() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/secret.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("secret.txt", "s"));
        markEncrypted(zip);

        ToolResult result = unzip(workspace, "{\"path\":\"download/secret.zip\"}");

        assertThat(result.success()).as(result.output()).isFalse();
        assertThat(result.output()).contains("不支持加密压缩包");
    }

    @Test
    void decodesGbkEntryNames() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/gbk.zip");
        Files.createDirectories(zip.getParent());
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip)) {
            out.setEncoding("GBK");
            out.setUseLanguageEncodingFlag(false);
            ZipArchiveEntry entry = new ZipArchiveEntry("报告.md");
            out.putArchiveEntry(entry);
            out.write("# 报告".getBytes(StandardCharsets.UTF_8));
            out.closeArchiveEntry();
        }

        ToolResult result = unzip(workspace, "{\"path\":\"download/gbk.zip\"}");

        assertThat(result.success()).as(result.output()).isTrue();
        assertThat(Files.exists(workspace.downloadDir("s").resolve("gbk/报告.md"))).isTrue();
    }

    @Test
    void extractsTarGz() throws Exception {
        PathWorkspace workspace = workspace();
        Path archive = workspace.resolveWritable("s", "download/src.tar.gz");
        Files.createDirectories(archive.getParent());
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);
        try (GZIPOutputStream gz = new GZIPOutputStream(Files.newOutputStream(archive));
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gz)) {
            TarArchiveEntry entry = new TarArchiveEntry("dir/a.txt");
            entry.setSize(data.length);
            tar.putArchiveEntry(entry);
            tar.write(data);
            tar.closeArchiveEntry();
        }

        ToolResult result = unzip(workspace, "{\"path\":\"download/src.tar.gz\"}");

        assertThat(result.success()).isTrue();
        assertThat(Files.readString(workspace.downloadDir("s").resolve("src/dir/a.txt"))).isEqualTo("hello");
    }

    @Test
    void listOnlyWritesNothing() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/peek.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("a.txt", "A"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/peek.zip\",\"list_only\":true}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("压缩包条目").contains("a.txt");
        assertThat(Files.exists(workspace.downloadDir("s").resolve("peek"))).isFalse();
    }

    @Test
    void rejectsTargetOutsideDownload() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/a.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("a.txt", "A"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/a.zip\",\"to\":\"upload/out\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("只读");
    }

    @Test
    void rejectsBackslashTraversal() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/win.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("..\\..\\evil.txt", "x"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/win.zip\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("越界");
    }

    @Test
    void keepsExistingDirectoryOnFailure() throws Exception {
        PathWorkspace workspace = workspace();
        Path existing = workspace.downloadDir("s").resolve("keep");
        Files.createDirectories(existing);
        Files.writeString(existing.resolve("old.txt"), "old");
        Path zip = workspace.resolveWritable("s", "download/keep.zip");
        writeZip(zip, Map.of("../escape.txt", "x"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/keep.zip\",\"to\":\"download/keep\"}");

        assertThat(result.success()).isFalse();
        assertThat(Files.readString(existing.resolve("old.txt"))).isEqualTo("old");
    }

    @Test
    void extractsTarSymbolicLink() throws Exception {
        PathWorkspace workspace = workspace();
        Path archive = workspace.resolveWritable("s", "download/link.tar.gz");
        Files.createDirectories(archive.getParent());
        byte[] data = "R".getBytes(StandardCharsets.UTF_8);
        try (GZIPOutputStream gz = new GZIPOutputStream(Files.newOutputStream(archive));
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gz)) {
            TarArchiveEntry link = new TarArchiveEntry("link", TarConstants.LF_SYMLINK);
            link.setLinkName("target");
            tar.putArchiveEntry(link);
            tar.closeArchiveEntry();
            TarArchiveEntry file = new TarArchiveEntry("real.txt");
            file.setSize(data.length);
            tar.putArchiveEntry(file);
            tar.write(data);
            tar.closeArchiveEntry();
        }

        ToolResult result = unzip(workspace, "{\"path\":\"download/link.tar.gz\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("跳过 1 个条目");
        assertThat(Files.exists(workspace.downloadDir("s").resolve("link/link"))).isFalse();
    }

    @Test
    void rejectsDownloadRootAsTarget() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/root.zip");
        Files.createDirectories(zip.getParent());
        writeZip(zip, Map.of("a.txt", "A"));

        ToolResult result = unzip(workspace, "{\"path\":\"download/root.zip\",\"to\":\"download/\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("子目录");
    }

    @Test
    void externalLang3SuppliesUserNames() {
        assertThat(org.apache.commons.lang3.SystemProperties.getUserName("fallback")).isNotNull();
    }

    @Test
    void enforcesEntryLimit() throws Exception {
        PathWorkspace workspace = workspace();
        Path zip = workspace.resolveWritable("s", "download/many.zip");
        Files.createDirectories(zip.getParent());
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip)) {
            for (int i = 0; i <= 2_000; i++) {
                ZipArchiveEntry entry = new ZipArchiveEntry("f" + i + ".txt");
                out.putArchiveEntry(entry);
                out.write('x');
                out.closeArchiveEntry();
            }
        }

        ToolResult result = unzip(workspace, "{\"path\":\"download/many.zip\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("条目数超过上限");
        assertThat(Files.exists(workspace.downloadDir("s").resolve("many"))).isFalse();
    }

    private static void writeZip(Path file, Map<String, String> entries) throws IOException {
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(file)) {
            for (Map.Entry<String, String> item : entries.entrySet()) {
                out.putArchiveEntry(new ZipArchiveEntry(item.getKey()));
                out.write(item.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeArchiveEntry();
            }
        }
    }

    /** 在本地文件头与中央目录项上置加密标志位，构造只读检测用的加密样本。 */
    private static void markEncrypted(Path file) throws IOException {
        byte[] data = Files.readAllBytes(file);
        setFlagBit(data, new int[]{0x50, 0x4b, 0x03, 0x04}, 6);
        setFlagBit(data, new int[]{0x50, 0x4b, 0x01, 0x02}, 8);
        Files.write(file, data);
    }

    private static void setFlagBit(byte[] data, int[] signature, int offset) {
        for (int i = 0; i + offset + 1 < data.length; i++) {
            boolean match = true;
            for (int j = 0; j < signature.length; j++) {
                if ((data[i + j] & 0xff) != signature[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                data[i + offset] = (byte) (data[i + offset] | 0x01);
            }
        }
    }
}
