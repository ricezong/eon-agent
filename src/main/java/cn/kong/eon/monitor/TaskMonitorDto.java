package cn.kong.eon.monitor;

import java.time.Instant;
import java.util.List;

/**
 * 任务监控投影：后端统一口径的过程数据分类视图。事实源为 transcript + 工作区文件 + 引擎 recap，
 * 投影可重建，不是事实源；version 供前端按版本刷新与断线对账。
 */
public record TaskMonitorDto(String sessionId, long version, String recap, EnvironmentInfo environment,
                             List<OutputRecord> outputs, List<BrowsedPageRecord> browsedPages,
                             List<SourceRecord> sources) {

    /** 来源：用户上传的文件/图片（带类型内容引用 + 文件对账）。 */
    public record SourceRecord(String path, String name, long size, String contentType, String kind,
                               Instant uploadedAt, boolean available, Long messageSeq) {
    }

    /** 网页查询：web_fetch 抓取记录（失败也保留为状态）。 */
    public record BrowsedPageRecord(String url, String host, boolean ok, int chars, String reason) {
    }

    /** 产出：file_output 工具视图 + 文件存在性对账。 */
    public record OutputRecord(String path, String name, long size, String contentType, String action,
                               String toolCallId, boolean available) {
    }

    /** 环境信息：非敏感摘要。 */
    public record EnvironmentInfo(String workspaceRoot, String model, String storageDir,
                                  boolean running) {
    }
}