package cn.kong.eon.tool.fs;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.tool.JsonArgs;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * 解压工作区压缩包到 download/：支持 zip / tar / tar.gz / gz，逐条目校验路径与限额，可只列条目。
 */
public final class UnzipTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "path": {"type": "string", "description": "压缩包路径（download/ 或 upload/ 前缀）"},
                "to": {"type": "string", "description": "解压目标目录（仅 download/ 前缀），默认 download/<包名>"},
                "list_only": {"type": "boolean", "description": "只列条目，不写盘"}
              },
              "required": ["path"],
              "additionalProperties": false
            }
            """;
    /** 单个压缩包最多解压的条目数。 */
    private static final int MAX_ENTRIES = 2_000;
    /** 单个文件解压后的字节上限。 */
    private static final long MAX_ENTRY_BYTES = 100L * 1024 * 1024;
    /** 单次解压的总字节上限。 */
    private static final long MAX_TOTAL_BYTES = 500L * 1024 * 1024;
    /** 解压总量相对压缩包大小的倍数上限，用于识别压缩炸弹；日志类文本包可达数百倍，阈值留足余量。 */
    private static final int MAX_RATIO = 1_000;
    /** 回执中列出的条目数上限。 */
    private static final int MAX_LISTED = 20;
    /** 回执中单个条目名的长度上限。 */
    private static final int MAX_NAME = 200;

    private final ObjectMapper mapper;

    public UnzipTool(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("unzip_file", "unzip_file",
                "解压工作区压缩包（zip / tar / tar.gz / gz）到 download/，可先只列条目看清内容。",
                ToolKind.WRITE, SCHEMA, false, true);
    }

    @Override
    public Duration timeout(Duration fallback) {
        return Duration.ofSeconds(300); // 500MB 上限在慢盘上可能接近分钟级，留足余量
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        Path dest = null;
        boolean created = false;
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String path = JsonArgs.requiredText(args, "path");
            boolean listOnly = args.path("list_only").asBoolean(false);
            Path source = context.workspace().resolve(context.sessionId(), path);
            if (!Files.isRegularFile(source)) {
                return ToolResult.failure(call, "不是普通文件");
            }
            Format format = detect(source);
            if (format == null) {
                return ToolResult.failure(call, "暂不支持的格式，仅支持 zip / tar / tar.gz / gz");
            }
            if (!listOnly) {
                String to = JsonArgs.text(args, "to", "download/" + baseName(path));
                Path root = context.workspace().resolve(context.sessionId(), "download");
                dest = context.workspace().resolveWritable(context.sessionId(), to);
                if (dest.equals(root)) {
                    return ToolResult.failure(call, "解压目标须是 download/ 下的子目录");
                }
                rejectSymlinkPath(root, dest);
                if (Files.exists(dest) && !Files.isDirectory(dest)) {
                    return ToolResult.failure(call, "目标路径已存在同名文件");
                }
                created = !Files.exists(dest);
                Files.createDirectories(dest);
            }
            Extraction extraction = new Extraction(dest, Files.size(source));
            walk(source, format, extraction);
            return extraction.result(call, context);
        } catch (Rejected e) {
            cleanup(dest, created);
            return ToolResult.failure(call, e.getMessage());
        } catch (IllegalArgumentException e) {
            cleanup(dest, created);
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            cleanup(dest, created);
            return ToolResult.failure(call, "解压失败: " + e.getMessage());
        }
    }

    /** 按扩展名判定格式，未知后缀按文件头兜底。 */
    private static Format detect(Path source) throws IOException {
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) {
            return Format.TAR_GZ;
        }
        if (name.endsWith(".zip")) {
            return Format.ZIP;
        }
        if (name.endsWith(".tar")) {
            return Format.TAR;
        }
        byte[] head;
        try (InputStream in = Files.newInputStream(source)) {
            head = in.readNBytes(4);
        }
        if (head.length == 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4) {
            return Format.ZIP;
        }
        if (head.length >= 2 && (head[0] & 0xff) == 0x1f && (head[1] & 0xff) == 0x8b) {
            return name.endsWith(".gz") && !looksLikeTar(source) ? Format.GZ : Format.TAR_GZ;
        }
        return null;
    }

    /** gzip 头之后是否为 tar 归档：读取解压后的 512 字节头，检查 ustar 标记。 */
    private static boolean looksLikeTar(Path source) {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(source))) {
            byte[] head = in.readNBytes(512);
            return head.length == 512
                    && "ustar".equals(new String(head, 257, 5, StandardCharsets.US_ASCII));
        } catch (IOException e) {
            return false;
        }
    }

    /** 默认目标目录名：去掉压缩后缀的文件名。 */
    private static String baseName(String path) {
        String name = path.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        String lower = name.toLowerCase(Locale.ROOT);
        for (String suffix : new String[]{".tar.gz", ".tgz", ".zip", ".tar", ".gz"}) {
            if (lower.endsWith(suffix)) {
                String base = name.substring(0, name.length() - suffix.length());
                return base.isBlank() ? "unpacked" : base;
            }
        }
        return "unpacked";
    }

    private static void walk(Path source, Format format, Extraction extraction) throws IOException {
        switch (format) {
            case ZIP -> walkZip(source, extraction);
            case TAR -> {
                try (InputStream in = Files.newInputStream(source);
                     TarArchiveInputStream tar = new TarArchiveInputStream(in, StandardCharsets.UTF_8.name())) {
                    walkTar(tar, extraction);
                }
            }
            case TAR_GZ -> {
                try (InputStream in = new GZIPInputStream(Files.newInputStream(source));
                     TarArchiveInputStream tar = new TarArchiveInputStream(in, StandardCharsets.UTF_8.name())) {
                    walkTar(tar, extraction);
                }
            }
            case GZ -> extractGz(source, extraction);
        }
    }

    private static void walkZip(Path source, Extraction extraction) throws IOException {
        Charset charset = zipCharset(source);
        try (ZipFile zip = new ZipFile(source, charset.name())) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                if (entry.isUnixSymlink()) {
                    extraction.acceptSkipped();
                    continue;
                }
                if (entry.getGeneralPurposeBit().usesEncryption()) {
                    throw new Rejected("不支持加密压缩包");
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    extraction.accept(entry.getName(), in);
                }
            }
        }
    }

    /**
     * 压缩包文件名编码：按条目原始字节判断，合法 UTF-8 就按 UTF-8，否则按 GBK 重读
     * （Windows 压缩工具写 GBK 名且不置 UTF-8 标志，解码结果不可信，只能看原始字节）。
     */
    private static Charset zipCharset(Path source) {
        try (ZipFile zip = new ZipFile(source, StandardCharsets.UTF_8.name())) {
            CharsetDecoder strict = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                byte[] raw = entries.nextElement().getRawName();
                if (raw == null) {
                    continue;
                }
                try {
                    strict.decode(ByteBuffer.wrap(raw));
                } catch (CharacterCodingException e) {
                    return Charset.forName("GBK");
                }
            }
            return StandardCharsets.UTF_8;
        } catch (IllegalArgumentException e) {
            return Charset.forName("GBK");
        } catch (IOException e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static void walkTar(TarArchiveInputStream tar, Extraction extraction) throws IOException {
        ArchiveEntry entry;
        while ((entry = tar.getNextEntry()) != null) {
            if (entry.isDirectory()) {
                continue;
            }
            if (entry instanceof TarArchiveEntry tarEntry
                    && (tarEntry.isSymbolicLink() || tarEntry.isLink())) {
                extraction.acceptSkipped();
                continue;
            }
            if (!tar.canReadEntryData(entry)) {
                extraction.acceptSkipped(); // 稀疏文件等特殊条目跳过，不整包报废
                continue;
            }
            extraction.accept(entry.getName(), tar);
        }
    }

    private static void extractGz(Path source, Extraction extraction) throws IOException {
        String name = source.getFileName().toString();
        String out = name.toLowerCase(Locale.ROOT).endsWith(".gz")
                ? name.substring(0, name.length() - 3) : name + ".out";
        try (InputStream in = new GZIPInputStream(Files.newInputStream(source))) {
            extraction.accept(out.isBlank() ? "unpacked" : out, in);
        }
    }

    /** 目标目录及其父链不得经过符号链接，避免解压写出工作区。 */
    private static void rejectSymlinkPath(Path root, Path dest) throws IOException {
        Path cursor = root;
        for (Path part : root.relativize(dest)) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) {
                throw new Rejected("目标路径包含符号链接");
            }
        }
    }

    /** 条目落点：规范化后必须仍在目标目录内，拦住 ../ 与绝对路径。 */
    private static Path safeTarget(Path dest, String name) throws IOException {
        Path target;
        try {
            target = dest.resolve(name.replace('\\', '/')).normalize();
        } catch (InvalidPathException e) {
            throw new Rejected("压缩包内的文件名无法落盘: " + name);
        }
        if (!target.startsWith(dest)) {
            throw new Rejected("压缩包内路径越界: " + name);
        }
        return target;
    }

    /** 复制条目内容，超单文件或剩余总量上限时中止。 */
    private static long copy(InputStream in, Path target, long remainingTotal) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long written = 0;
        try (OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                written += read;
                if (written > MAX_ENTRY_BYTES) {
                    throw new Rejected("单个文件超过大小上限");
                }
                if (written > remainingTotal) {
                    throw new Rejected("解压总量超过上限");
                }
                out.write(buffer, 0, read);
            }
        }
        return written;
    }

    /** 失败时只清理本次新建的目标目录；已存在目录保持原样，避免删除既有数据。 */
    private static void cleanup(Path dest, boolean created) {
        if (dest == null || !created) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dest)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理尽力而为，不覆盖主错误
                }
            });
        } catch (IOException ignored) {
            // 目录未被创建或清理失败，均不影响主错误
        }
    }

    private static String describeSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " 字节";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    /** 支持的归档格式。 */
    private enum Format {
        ZIP, TAR, TAR_GZ, GZ
    }

    /** 需要直接反馈给模型的拒绝原因。 */
    private static final class Rejected extends IOException {
        Rejected(String message) {
            super(message);
        }
    }

    /** 回执里展示的条目名：截断超长名并替换控制字符，避免伪造回执行。 */
    private static String displayName(String name) {
        String flat = name.replaceAll("\\p{Cntrl}", "?");
        return flat.length() <= MAX_NAME ? flat : flat.substring(0, MAX_NAME) + "…";
    }

    /** 解压过程状态：目标目录为 null 表示只列条目不写盘。 */
    private final class Extraction {

        private final Path dest;
        private final long sourceBytes;
        private final List<String> samples = new ArrayList<>();
        private int files;
        private int skipped;
        private long total;
        private boolean truncated;

        Extraction(Path dest, long sourceBytes) {
            this.dest = dest;
            this.sourceBytes = sourceBytes;
        }

        /** 记录一个被跳过的条目：符号链接、硬链接或无法读取的特殊条目。 */
        void acceptSkipped() {
            skipped++;
        }

        /** 处理一个文件条目：计数、限额、写盘或仅记名。 */
        void accept(String name, InputStream in) throws IOException {
            if (++files > MAX_ENTRIES) {
                throw new Rejected("条目数超过上限 " + MAX_ENTRIES);
            }
            if (samples.size() < MAX_LISTED) {
                samples.add(displayName(name));
            } else {
                truncated = true;
            }
            if (dest == null) {
                return;
            }
            Path target = safeTarget(dest, name);
            Files.createDirectories(target.getParent());
            total += copy(in, target, MAX_TOTAL_BYTES - total);
            if (sourceBytes > 0 && total > sourceBytes * MAX_RATIO) {
                throw new Rejected("解压总量超过压缩比上限");
            }
        }

        /** 生成文本回执与产出视图。 */
        ToolResult result(ToolCall call, ToolContext context) {
            String rel = dest == null ? null : context.workspace().relativize(context.sessionId(), dest);
            StringBuilder out = new StringBuilder();
            if (dest == null) {
                out.append("压缩包条目：").append(files).append(" 个文件");
            } else {
                out.append("已解压 ").append(files).append(" 个文件到 ").append(rel)
                        .append("（共 ").append(describeSize(total)).append("）");
            }
            if (skipped > 0) {
                out.append("，跳过 ").append(skipped).append(" 个条目");
            }
            out.append("\n");
            for (String sample : samples) {
                out.append("- ").append(sample).append("\n");
            }
            if (truncated) {
                out.append(dest == null
                        ? "（仅列前 " + samples.size() + " 条）\n"
                        : "（仅列前 " + samples.size() + " 条，完整目录用 list_dir 查看）\n");
            }
            if (rel == null) {
                return ToolResult.success(call, out.toString());
            }
            String name = dest.getFileName().toString();
            return ToolResult.success(call, out.toString(),
                    ToolViews.fileOutput(mapper, rel, name, total, "inode/directory", "extract"));
        }
    }
}
