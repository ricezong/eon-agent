package cn.kong.eon.tool.media;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 资源链接表与地址编码：视频站/音乐站识别、搜索页模板、第三方解析源。
 * 表内顺序即展示顺序（解析源按响应速度从快到慢）；只做字符串拼接，不发起网络请求。
 */
public final class ResourceLinks {

    /** 用户查询词的长度上限。 */
    static final int MAX_QUERY_CHARS = 100;

    /** 页面地址的长度上限。 */
    static final int MAX_PAGE_URL_CHARS = 2048;

    /** 百分号编码的十六进制字符表。 */
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    /** 带协议头的地址。 */
    private static final Pattern SCHEME = Pattern.compile("^[a-z][a-z0-9+.-]*://", Pattern.CASE_INSENSITIVE);

    /** 不带协议头的裸域名地址。 */
    private static final Pattern BARE_HOST = Pattern.compile(
            "^(?:[\\w-]+\\.)+[a-z]{2,}(?::\\d+)?(?:[/?#]|$)", Pattern.CASE_INSENSITIVE);

    /** 视频站识别表：命中后用于在结果里标注平台。 */
    public static final List<VideoSite> VIDEO_SITES = List.of(
            video("腾讯视频", "(^|\\.)(v\\.qq\\.com|m\\.v\\.qq\\.com|3g\\.v\\.qq\\.com)$"),
            video("爱奇艺", "(^|\\.)iqiyi\\.com$|(^|\\.)iq\\.com$"),
            video("优酷", "(^|\\.)youku\\.com$"),
            video("哔哩哔哩", "(^|\\.)bilibili\\.com$"),
            video("芒果TV", "(^|\\.)mgtv\\.com$"),
            video("搜狐视频", "(^|\\.)sohu\\.com$"),
            video("乐视", "(^|\\.)le\\.com$"),
            video("土豆", "(^|\\.)tudou\\.com$"),
            video("PPTV", "(^|\\.)pptv\\.com$"),
            video("1905电影网", "(^|\\.)1905\\.com$"),
            video("AcFun", "(^|\\.)acfun\\.cn$"),
            video("音悦台", "(^|\\.)yinyuetai\\.com$"),
            video("华数", "(^|\\.)wasu\\.cn$"),
            video("暴风影音", "(^|\\.)baofeng\\.com$"));

    /** 音乐站识别表：命中后提示改走音乐搜索。 */
    public static final List<MusicSite> MUSIC_SITES = List.of(
            music("网易云音乐", "(^|\\.)music\\.163\\.com$"),
            music("QQ音乐", "(^|\\.)y\\.qq\\.com$"),
            music("酷狗音乐", "(^|\\.)kugou\\.com$"),
            music("酷我音乐", "(^|\\.)kuwo\\.cn$"),
            music("虾米音乐", "(^|\\.)xiami\\.com$"),
            music("千千音乐", "(^|\\.)taihe\\.com$"),
            music("蜻蜓FM", "(^|\\.)qingting\\.fm$"),
            music("荔枝FM", "(^|\\.)lizhi\\.fm$"),
            music("咪咕音乐", "(^|\\.)migu\\.cn$"),
            music("喜马拉雅", "(^|\\.)ximalaya\\.com$"));

    /** 视频站搜索页模板。 */
    public static final List<SearchSite> VIDEO_SEARCH_SITES = List.of(
            search("腾讯视频", "https://v.qq.com/x/search/?q={query}"),
            search("爱奇艺", "https://so.iqiyi.com/so/q_{query}"),
            search("优酷", "https://so.youku.com/search_video/q_{query}"),
            search("哔哩哔哩", "https://search.bilibili.com/all?keyword={query}"),
            search("芒果TV", "https://so.mgtv.com/so?k={query}"),
            search("搜狐视频", "https://so.tv.sohu.com/mts?wd={query}"),
            search("乐视", "https://so.le.com/s?wd={query}"),
            search("AcFun", "https://www.acfun.cn/search?keyword={query}"));

    /** 视频平台别名：统一映射到搜索页的展示名。 */
    private static final Map<String, String> VIDEO_PLATFORM_ALIASES = Map.ofEntries(
            Map.entry("腾讯视频", "腾讯视频"), Map.entry("腾讯", "腾讯视频"), Map.entry("tencent", "腾讯视频"),
            Map.entry("爱奇艺", "爱奇艺"), Map.entry("iqiyi", "爱奇艺"),
            Map.entry("优酷", "优酷"), Map.entry("youku", "优酷"),
            Map.entry("哔哩哔哩", "哔哩哔哩"), Map.entry("哔哩", "哔哩哔哩"),
            Map.entry("b站", "哔哩哔哩"), Map.entry("bilibili", "哔哩哔哩"),
            Map.entry("芒果tv", "芒果TV"), Map.entry("芒果", "芒果TV"),
            Map.entry("搜狐视频", "搜狐视频"), Map.entry("搜狐", "搜狐视频"), Map.entry("sohu", "搜狐视频"),
            Map.entry("乐视", "乐视"), Map.entry("le", "乐视"),
            Map.entry("acfun", "AcFun"), Map.entry("a站", "AcFun"));

    /** 音乐站搜索页模板。 */
    public static final List<SearchSite> MUSIC_SEARCH_SITES = List.of(
            search("网易云音乐", "https://music.163.com/#/search/m/?s={query}&type=1"),
            search("QQ音乐", "https://y.qq.com/n/ryqq/search?w={query}"),
            search("酷狗音乐", "https://www.kugou.com/yy/html/search.html#searchType=song&searchKeyWord={query}"),
            search("酷我音乐", "https://www.kuwo.cn/search/list?key={query}"),
            search("喜马拉雅", "https://www.ximalaya.com/search/{query}"));

    /** 音乐入口模板：第三方站点按歌名搜索。 */
    public static final String MUSIC_ENTRY = "https://www.jbsou.cn/?name={query}&type=qq";

    /** 第三方视频解析源表，顺序按响应速度从快到慢。 */
    public static final List<ParseSource> PARSE_SOURCES = List.of(
            new ParseSource("纯净1", "https://im1907.top/?jx=", null, true),
            new ParseSource("jbsou解析", "https://vip.jbsou.cn/?jk=https%3A%2F%2Faibox.eu.org%2F%3Furl%3D&url=", null, true),
            new ParseSource("麒麟解析", "https://free.maccms.xyz/?url=", null, false),
            new ParseSource("TXNQ解析", "https://art.txnp.cn/?url=", "&jk=%E5%8E%BB%E6%8F%92%E6%92%AD", true),
            new ParseSource("LX解析", "https://jx.lxyy.club/index.php?url=", null, false),
            new ParseSource("冰豆解析", "https://bd.jx.cn/?url=", null, false),
            new ParseSource("七七云解析", "https://jx.77flv.cc/?url=", null, false),
            new ParseSource("云析", "https://yparse.ik9.cc/index.php?url=", null, true),
            new ParseSource("七哥解析", "https://jx.202617.xyz/tv.php?url=", null, true));

    private ResourceLinks() {
    }

    /** 视频站点：展示名与域名正则。 */
    public record VideoSite(String name, Pattern host) {
    }

    /** 音乐站点：展示名与域名正则。 */
    public record MusicSite(String name, Pattern host) {
    }

    /** 搜索页：展示名与含 {query} 占位符的模板。 */
    public record SearchSite(String name, String template) {

        /** 按编码后的关键词生成搜索页地址。 */
        public String url(String encodedQuery) {
            return template.replace("{query}", encodedQuery);
        }
    }

    /** 第三方解析源：展示名、前缀、后缀与是否支持选集。 */
    public record ParseSource(String name, String base, String suffix, boolean selectable) {

        /** 按编码后的页面地址生成解析链接。 */
        public String url(String encodedPageUrl) {
            return base + encodedPageUrl + (suffix == null ? "" : suffix);
        }
    }

    /** 按歌名生成第三方音乐入口。 */
    public static String musicEntry(String encodedQuery) {
        return MUSIC_ENTRY.replace("{query}", encodedQuery);
    }

    /** 匹配视频站，未命中返回空。 */
    public static Optional<VideoSite> videoSite(String host) {
        String normalized = host == null ? "" : host.toLowerCase(Locale.ROOT);
        return VIDEO_SITES.stream().filter(site -> site.host().matcher(normalized).find()).findFirst();
    }

    /** 按平台名或别名匹配视频站搜索页，未命中返回空。 */
    public static Optional<SearchSite> videoPlatform(String platform) {
        String key = platform == null ? "" : platform.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Zs}]+", "");
        String name = VIDEO_PLATFORM_ALIASES.get(key);
        if (name == null) {
            return Optional.empty();
        }
        return VIDEO_SEARCH_SITES.stream().filter(site -> site.name().equals(name)).findFirst();
    }

    /** 匹配音乐站，未命中返回空。 */
    public static Optional<MusicSite> musicSite(String host) {
        String normalized = host == null ? "" : host.toLowerCase(Locale.ROOT);
        return MUSIC_SITES.stream().filter(site -> site.host().matcher(normalized).find()).findFirst();
    }

    /** 用户查询词的百分号编码：只保留字母、数字与 -._~，空格和符号全部转义。 */
    public static String encodeQuery(String value) {
        return percentEncode(value, false);
    }

    /** 页面地址的百分号编码：保留已存在的 %XX 转义，避免浏览器复制下来的地址被二次编码。 */
    public static String encodeUrl(String value) {
        return percentEncode(value, true);
    }

    /**
     * 页面地址归一化：补全协议，校验 http(s)、主机名、空白与长度。
     *
     * @param raw 用户输入的页面地址
     * @return 归一化后的 URI
     */
    public static URI normalizePageUrl(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("页面地址为空");
        }
        if (value.length() > MAX_PAGE_URL_CHARS) {
            throw new IllegalArgumentException("页面地址超过 " + MAX_PAGE_URL_CHARS + " 字符");
        }
        if (value.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("页面地址包含空白字符");
        }
        if (!SCHEME.matcher(value).find()) {
            if (!BARE_HOST.matcher(value).find()) {
                throw new IllegalArgumentException("页面地址格式无效");
            }
            value = "https://" + value;
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("页面地址格式无效");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("仅支持 http/https 页面地址");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("页面地址不允许包含用户信息");
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            throw new IllegalArgumentException("页面地址端口无效");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("页面地址缺少主机名");
        }
        return uri;
    }

    // UTF-8 逐字节编码：未保留字符原样输出，其余转 %XX；保留模式下已存在的转义保持不变
    private static String percentEncode(String value, boolean preserveEscapes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            int current = bytes[i] & 0xFF;
            if (isUnreserved(current)) {
                out.append((char) current);
            } else if (preserveEscapes && current == '%' && i + 2 < bytes.length
                    && isHex(bytes[i + 1]) && isHex(bytes[i + 2])) {
                out.append('%');
            } else {
                out.append('%').append(HEX[current >> 4]).append(HEX[current & 0x0F]);
            }
        }
        return out.toString();
    }

    private static boolean isUnreserved(int value) {
        return (value >= 'a' && value <= 'z')
                || (value >= 'A' && value <= 'Z')
                || (value >= '0' && value <= '9')
                || value == '-' || value == '.' || value == '_' || value == '~';
    }

    private static boolean isHex(byte value) {
        int current = value & 0xFF;
        return (current >= '0' && current <= '9')
                || (current >= 'A' && current <= 'F')
                || (current >= 'a' && current <= 'f');
    }

    private static VideoSite video(String name, String regex) {
        return new VideoSite(name, Pattern.compile(regex));
    }

    private static MusicSite music(String name, String regex) {
        return new MusicSite(name, Pattern.compile(regex));
    }

    private static SearchSite search(String name, String template) {
        return new SearchSite(name, template);
    }
}
