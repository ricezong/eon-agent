package cn.kong.eon.chat.upload;

import java.util.regex.Pattern;

/** 上传落盘名（uuid-原名）与展示名互转，摄入/耐久卡/引用解析共用。 */
public final class UploadNames {

    private static final Pattern UUID_PREFIX =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-(.+)$");

    private UploadNames() {
    }

    /** 落盘文件名回展示原名；非 uuid 前缀原样返回。 */
    public static String displayName(String fileName) {
        var matcher = UUID_PREFIX.matcher(fileName);
        return matcher.matches() ? matcher.group(1) : fileName;
    }
}