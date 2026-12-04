package cn.kong.eon.chat.upload;

import java.util.Locale;

import cn.kong.agent.engine.msg.ContentKind;

/**
 * 媒体类型 → 内容类别归一化。摄入与耐久卡共用同一口径，避免分类漂移。
 * 图片走视觉，音频/视频/文档/通用文件由耐久卡承载、读工具按需取字节。
 */
public final class ContentKinds {

    private ContentKinds() {
    }

    /** 按 MIME 判定内容类别；未知归通用文件。 */
    public static ContentKind of(String mediaType) {
        String mime = mediaType == null ? "" : mediaType.toLowerCase(Locale.ROOT).strip();
        if (mime.startsWith("image/")) {
            return ContentKind.IMAGE;
        }
        if (mime.startsWith("audio/")) {
            return ContentKind.AUDIO;
        }
        if (mime.startsWith("video/")) {
            return ContentKind.VIDEO;
        }
        if (mime.equals("application/pdf")
                || mime.equals("application/msword")
                || mime.startsWith("application/vnd.openxmlformats")
                || mime.startsWith("application/vnd.ms-")
                || mime.startsWith("application/vnd.oasis.opendocument")
                || mime.equals("text/markdown")) {
            return ContentKind.DOCUMENT;
        }
        return ContentKind.FILE;
    }

    /** 类别中文标签（耐久卡/卡片展示用）。 */
    public static String label(ContentKind kind) {
        return switch (kind) {
            case IMAGE -> "图片";
            case AUDIO -> "音频";
            case VIDEO -> "视频";
            case DOCUMENT -> "文档";
            case FILE -> "文件";
        };
    }
}