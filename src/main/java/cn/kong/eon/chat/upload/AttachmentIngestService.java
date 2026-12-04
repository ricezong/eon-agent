package cn.kong.eon.chat.upload;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;

import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import cn.kong.eon.web.ApiException;
import org.springframework.stereotype.Service;

/**
 * 附件摄入归一化：上传→工作区落盘＋带类型内容引用，消息体只留指针（可压缩）；
 * 图片降采样落盘（视觉直读降采样版），非图片字节由 read_file 按需取回、模型可见面交耐久卡。
 * 字节真相源在工作区文件。超阈粘贴转文件在前端完成（暂存 chip）。
 */
@Service
public class AttachmentIngestService {

    private final PathWorkspace workspace;
    private final EonProperties properties;

    public AttachmentIngestService(PathWorkspace workspace, EonProperties properties) {
        this.workspace = workspace;
        this.properties = properties;
    }

    /** 上传：按媒体类型归类落盘，产出带类型内容引用（不再产散文提示）。 */
    public Ingested ingestUpload(String sessionId, String originalName, byte[] bytes, String mediaType) {
        ContentKind kind = ContentKinds.of(mediaType);
        boolean image = kind == ContentKind.IMAGE;
        long capMb = image ? properties.attachments().imageMaxMb() : properties.attachments().fileMaxMb();
        if (bytes.length > capMb * 1024 * 1024) {
            throw ApiException.badRequest("payload_too_large", "附件超过大小上限");
        }
        String safe = originalName == null || originalName.isBlank() ? "file" : originalName.replaceAll("[^\\w.\\-]", "_");
        if (safe.length() > 128) {
            safe = safe.substring(0, 128);
        }
        String rel = UUID.randomUUID() + "-" + safe;
        byte[] stored = image ? downsample(bytes, mediaType) : bytes;
        Path target = write(sessionId, rel, stored);
        String displayName = originalName == null || originalName.isBlank()
                ? "file" : originalName.replaceAll("[\\r\\n\\t]", " ");
        ContentRef ref = new ContentRef(kind, target.toString(), mediaType, stored.length, displayName);
        return new Ingested(List.of(ref));
    }

    /** 摄入产物：带类型内容引用。 */
    public record Ingested(List<ContentRef> content) {
    }

    // 像素预检防压缩炸弹；超最长边降采样；解析失败保留原字节（适配器层另有字节上限兜底）
    private byte[] downsample(byte[] bytes, String mediaType) {
        try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            java.util.Iterator<javax.imageio.ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return bytes;
            }
            javax.imageio.ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                int w0 = reader.getWidth(0);
                int h0 = reader.getHeight(0);
                if ((long) w0 * h0 > 100_000_000L) {
                    throw ApiException.badRequest("payload_too_large", "图片像素超过上限");
                }
                int max = properties.attachments().downsampleMaxPx();
                if (w0 <= max && h0 <= max) {
                    return bytes;
                }
                BufferedImage img = reader.read(0);
                double scale = Math.min((double) max / w0, (double) max / h0);
                int w = Math.max(1, (int) (w0 * scale));
                int h = Math.max(1, (int) (h0 * scale));
                boolean png = "image/png".equals(mediaType);
                BufferedImage scaled = new BufferedImage(w, h, png ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                Graphics2D g = scaled.createGraphics();
                g.drawImage(img, 0, 0, w, h, null);
                g.dispose();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(scaled, png ? "png" : "jpg", out);
                return out.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            return bytes;
        }
    }

    private Path write(String sessionId, String rel, byte[] bytes) {
        try {
            Path target = workspace.resolveIngest(sessionId, rel);
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
            return target;
        } catch (IOException e) {
            throw new IllegalStateException("附件落盘失败", e);
        }
    }
}