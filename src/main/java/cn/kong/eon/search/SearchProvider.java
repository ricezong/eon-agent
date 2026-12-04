package cn.kong.eon.search;

import java.util.List;

/**
 * 检索提供方 SPI：把各搜索源的私有协议归一化为统一的查询/结果模型。
 * 实现负责构造请求、解析响应、失败时抛 {@link SearchException}。
 */
public interface SearchProvider {

    /** 提供方标识（tavily/serper/baidu），与工具 source 参数对应。 */
    String name();

    /** 执行检索，返回归一化结果；失败抛 SearchException。 */
    Response search(Query query);

    /**
     * 归一化检索查询。
     *
     * @param query      检索词
     * @param maxResults 返回条数上限
     * @param site       限定站点域名，null 表示不限
     * @param recency    时效过滤（week/month/semiyear/year），null 表示不限
     * @param topic      主题（general/news），null 按通用
     */
    record Query(String query, int maxResults, String site, String recency, String topic) {
    }

    /**
     * 归一化单条结果。
     *
     * @param title   标题
     * @param url     来源链接
     * @param snippet 摘要正文
     * @param date    发布日期，未知为空串
     */
    record Hit(String title, String url, String snippet, String date) {
    }

    /**
     * 归一化检索响应。
     *
     * @param hits   结果列表
     * @param answer 提供方生成的 AI 摘要，无则为 null
     */
    record Response(List<Hit> hits, String answer) {
    }
}