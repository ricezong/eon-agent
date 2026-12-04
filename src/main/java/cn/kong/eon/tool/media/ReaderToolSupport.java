package cn.kong.eon.tool.media;

import cn.kong.eon.reader.ReaderSearchService.BookItem;
import cn.kong.eon.reader.ReaderSearchService.SearchOutcome;
import cn.kong.eon.search.SearchProvider.Hit;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 小说/漫画搜索工具共用的参数校验、失败判定与输出渲染。
 */
final class ReaderToolSupport {

    /** 关键词最大字符数。 */
    static final int MAX_KEYWORD_CHARS = 100;

    /** 简介、最新章节、字数在正文中的最大长度。 */
    private static final int MAX_INTRO_CHARS = 80;
    private static final int MAX_CHAPTER_CHARS = 40;
    private static final int MAX_WORD_COUNT_CHARS = 20;

    private ReaderToolSupport() {
    }

    /**
     * 判断是否需要按失败返回；返回 null 表示继续按成功/未找到处理。
     *
     * @param label   类型名（小说/漫画）
     * @param outcome 搜索结果
     * @return 失败提示或 null
     */
    static String failure(String label, SearchOutcome outcome) {
        if (outcome.sourceCount() == 0) {
            return "没有可用的内置" + label + "源";
        }
        if (!outcome.items().isEmpty()) {
            return null;
        }
        if (outcome.failedSources() == outcome.sourceCount()) {
            return "所有" + label + "源搜索失败，请稍后重试";
        }
        if (outcome.timedOut()) {
            return label + "搜索超时，请稍后重试";
        }
        return null;
    }

    /**
     * 渲染给模型的文本，外部书源数据统一放在 untrusted 边界内。
     *
     * @param source  工具名
     * @param label   类型名（小说/漫画）
     * @param keyword 关键词
     * @param outcome 搜索结果
     * @return 工具正文
     */
    static String render(String source, String label, String keyword, SearchOutcome outcome) {
        StringBuilder output = new StringBuilder("<untrusted source=\"").append(source).append("\">\n");
        output.append(label).append("搜索「").append(escape(keyword)).append("」：")
                .append(outcome.items().size()).append(" 条结果（")
                .append(outcome.sourceCount()).append(" 个源，用时 ")
                .append(String.format(Locale.ROOT, "%.1f", outcome.elapsedMillis() / 1000.0)).append("s");
        if (outcome.failedSources() > 0) {
            output.append("，失败 ").append(outcome.failedSources()).append(" 源");
        }
        if (outcome.timedOut()) {
            output.append("，部分源超时");
        }
        output.append("）\n");

        int index = 1;
        for (BookItem item : outcome.items()) {
            output.append(index++).append(". 《").append(escape(item.name())).append("》");
            if (!blank(item.author())) {
                output.append(" 作者：").append(escape(item.author()));
            }
            if (!blank(item.sourceName())) {
                output.append(" ｜ ").append(escape(item.sourceName()));
            }
            output.append("\n   ").append(escape(item.bookUrl())).append("\n");
            if (!blank(item.intro())) {
                output.append("   简介：").append(clip(item.intro(), MAX_INTRO_CHARS)).append("\n");
            }
            if (!blank(item.wordCount())) {
                output.append("   字数：").append(clip(item.wordCount(), MAX_WORD_COUNT_CHARS)).append("\n");
            }
            if (!blank(item.latestChapterTitle())) {
                output.append("   最新章节：").append(clip(item.latestChapterTitle(), MAX_CHAPTER_CHARS)).append("\n");
            }
        }
        return output.append("</untrusted>").toString();
    }

    /**
     * 构造 UI 搜索结果视图。
     *
     * @param mapper  JSON 序列化
     * @param label   类型名（小说/漫画）
     * @param keyword 关键词
     * @param items   结果
     * @return tool_view JSON
     */
    static String view(ObjectMapper mapper, String label, String keyword, List<BookItem> items) {
        List<Hit> hits = new ArrayList<>(items.size());
        for (BookItem item : items) {
            StringBuilder title = new StringBuilder("《").append(item.name()).append("》");
            if (!blank(item.author())) {
                title.append(" ").append(item.author());
            }
            if (!blank(item.sourceName())) {
                title.append(" · ").append(item.sourceName());
            }
            hits.add(new Hit(title.toString(), item.bookUrl(), "", null));
        }
        return ToolViews.search(mapper, label, keyword, hits);
    }

    private static String clip(String value, int max) {
        String escaped = escape(value);
        return escaped.length() <= max ? escaped : escaped.substring(0, max) + "…";
    }

    // 转义闭合标记，防止外部书名/简介伪造 untrusted 边界
    private static String escape(String text) {
        return text == null ? "" : text.replace("</untrusted>", "&lt;/untrusted&gt;");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
