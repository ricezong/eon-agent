package cn.kong.eon.chat.upload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.prompt.Attachment;
import cn.kong.agent.engine.prompt.AttachmentProvider;
import cn.kong.eon.file.MediaTypes;
import cn.kong.eon.storage.artifact.PathWorkspace;
import org.springframework.stereotype.Component;

/**
 * 会话上传材料耐久卡：复用引擎永不压缩、每轮再水化的附件通道，承载非图片内容的模型可见面。
 * 数据源为工作区 upload/ 字节真相源（与「来源」面板同源），压缩/重启后仍在；图片已直读，此处仅留指针。
 * 只承载小元数据引用卡，大正文由 read_file 按需取回；超附件正文字符上限由内核截断兜底。
 */
@Component
public class UploadsAttachmentProvider implements AttachmentProvider {

    private final PathWorkspace workspace;

    public UploadsAttachmentProvider(PathWorkspace workspace) {
        this.workspace = workspace;
    }

    @Override
    public String kind() {
        return "session_uploads";
    }

    @Override
    public int order() {
        return 1100; // 尾部附件：布局在窗口历史之后
    }

    @Override
    public Attachment render(String sessionId) {
        Path dir = workspace.uploadDir(sessionId);
        if (!Files.isDirectory(dir)) {
            return null;
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(files::add);
        } catch (IOException e) {
            return null;
        }
        if (files.isEmpty()) {
            return null;
        }
        // 近期上传优先，超上限截断时保留最新材料
        files.sort(Comparator.comparingLong(UploadsAttachmentProvider::lastModified).reversed());
        StringBuilder sb = new StringBuilder(
                "本会话用户上传的材料（字节在工作区，用 read_file 按需读取；图片已直读，此处仅留指针）：\n");
        for (Path file : files) {
            ContentKind kind = ContentKinds.of(MediaTypes.probe(file));
            String rel = workspace.relativize(sessionId, file);
            sb.append("- [").append(ContentKinds.label(kind)).append("] ")
                    .append(UploadNames.displayName(file.getFileName().toString()))
                    .append("（").append(rel).append("，").append(size(file)).append(" 字节）\n");
        }
        return new Attachment("session_uploads", "session-uploads", sb.toString());
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    private static long lastModified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }
}