package cn.kong.eon.runtime;

import cn.kong.agent.engine.RuntimeConfig;
import cn.kong.agent.engine.boot.EngineProperties;
import cn.kong.agent.engine.port.tool.ToolRegistry;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.memory.MemoryStore;
import cn.kong.eon.reader.ReaderSearchService;
import cn.kong.eon.search.BaiduSearchProvider;
import cn.kong.eon.search.SearchProvider;
import cn.kong.eon.search.TavilySearchProvider;
import cn.kong.eon.tool.EonToolSet;
import cn.kong.eon.tool.agent.AskQuestionTool;
import cn.kong.eon.tool.agent.UpdateMemoryTool;
import cn.kong.eon.tool.fs.DownloadFileTool;
import cn.kong.eon.tool.fs.ListDirTool;
import cn.kong.eon.tool.fs.ReadFileTool;
import cn.kong.eon.tool.fs.UnzipTool;
import cn.kong.eon.tool.fs.WriteFileTool;
import cn.kong.eon.tool.media.ComicSearchTool;
import cn.kong.eon.tool.media.MusicSearchTool;
import cn.kong.eon.tool.media.NovelSearchTool;
import cn.kong.eon.tool.media.VideoSearchTool;
import cn.kong.eon.tool.web.WebFetchTool;
import cn.kong.eon.tool.web.WebSearchTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 引擎组合根：工具注册表、引擎配置与系统提示词。端口适配器、分节与钩子由组件扫描装配，
 * AgentRuntime 经引擎自动装配生成。
 */
@Configuration
public class EngineBeans {

    private static final Logger log = LoggerFactory.getLogger(EngineBeans.class);

    @Bean("toolHttpClient")
    public HttpClient toolHttpClient(EonProperties properties) {
        return httpClient(properties, false);
    }

    /** 抓取专用客户端：带 Cookie 池以回放重定向链上的会话，其余与通用客户端一致。 */
    @Bean("webFetchHttpClient")
    public HttpClient webFetchHttpClient(EonProperties properties) {
        return httpClient(properties, true);
    }

    private static HttpClient httpClient(EonProperties properties, boolean withCookies) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER);
        if (withCookies) {
            builder.cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }
        EonProperties.Proxy proxy = properties.tools().proxy();
        if (proxy.enabled()) {
            builder.proxy(ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())));
        }
        return builder.build();
    }

    @Bean(name = "webFetchPool", destroyMethod = "shutdown")
    public ExecutorService webFetchPool() {
        return Executors.newFixedThreadPool(3, runnable -> {
            Thread thread = new Thread(runnable, "web-fetch-" + System.nanoTime());
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    public ToolRegistry toolRegistry(EonProperties properties, ObjectMapper mapper,
                                     @Qualifier("toolHttpClient") HttpClient toolHttpClient,
                                     @Qualifier("webFetchHttpClient") HttpClient webFetchHttpClient,
                                     @Qualifier("webFetchPool") ExecutorService webFetchPool,
                                     MemoryStore memoryStore,
                                     ReaderSearchService readerSearch) {
        EonToolSet set = new EonToolSet();
        var search = properties.webSearch();
        Duration searchTimeout = Duration.ofSeconds(search.timeoutSeconds());
        var tavily = search.tavily();
        var baidu = search.baidu();
        Map<String, SearchProvider> providers = Map.of(
                "tavily", new TavilySearchProvider(mapper, toolHttpClient, tavily.apiKey(), tavily.baseUrl(), searchTimeout),
                "baidu", new BaiduSearchProvider(mapper, toolHttpClient, baidu.apiKey(), baidu.baseUrl(), baidu.searchSource(), searchTimeout));
        set.register(new WebSearchTool(mapper, providers, search.defaultSource(),
                search.topK(), search.recencyFilter(), searchTimeout));

        var fetch = properties.tools().webFetch();
        set.register(new WebFetchTool(mapper, webFetchHttpClient, fetch.maxContentLength(),
                fetch.maxUrls(), Duration.ofSeconds(fetch.perUrlTimeoutSeconds()),
                Duration.ofSeconds(fetch.totalTimeoutSeconds()), webFetchPool,
                new WebFetchTool.Policy(fetch.userAgent(), fetch.maxRedirects(), fetch.retries())));

        set.register(new MusicSearchTool(mapper));
        set.register(new VideoSearchTool(mapper));
        set.register(new NovelSearchTool(mapper, readerSearch));
        set.register(new ComicSearchTool(mapper, readerSearch));

        var read = properties.tools().readFile();
        set.register(new ReadFileTool(mapper, read.maxFileSizeMb() * 1024L * 1024));
        set.register(new WriteFileTool(mapper, properties.tools().writeFile().maxContentChars()));
        set.register(new ListDirTool(mapper, properties.tools().listDir().maxEntries()));

        var download = properties.tools().download();
        set.register(new DownloadFileTool(mapper, toolHttpClient,
                download.maxFileSizeMb() * 1024L * 1024,
                Duration.ofSeconds(download.timeoutSeconds())));
        set.register(new UnzipTool(mapper));

        set.register(new UpdateMemoryTool(mapper, memoryStore, properties.limits().maxMemoryChars()));
        set.register(new AskQuestionTool(mapper, Duration.ofSeconds(properties.interaction().timeoutSeconds())));

        set.validate(properties.tools().maxTools(), properties.tools().maxToolSchemaChars());
        log.info("工具注册完成: count={}", set.size());
        return set.build();
    }

    /** 引擎配置：agent.engine.* 绑定之上叠加会话预算；破坏性审批经引擎门禁出舱。 */
    @Bean
    public RuntimeConfig runtimeConfig(EngineProperties engineProperties, EonProperties properties) {
        RuntimeConfig base = engineProperties.toRuntimeConfig();
        return RuntimeConfig.builder()
                .maxTurns(base.maxTurns())
                .toolParallelism(base.toolParallelism())
                .fastToolParallelism(base.fastToolParallelism())
                .toolTimeout(base.toolTimeout())
                .autoApproveDestructive(false)
                .repeatedToolCallThreshold(base.repeatedToolCallThreshold())
                .maxBudgetTokens(properties.budget().maxTokens())
                .maxContextTokens(base.maxContextTokens())
                .outputReserveTokens(base.outputReserveTokens())
                .safetyFixedTokens(base.safetyFixedTokens())
                .safetyRatio(base.safetyRatio())
                .tailGuardBlocks(base.tailGuardBlocks())
                .thinkingReplayTurns(base.thinkingReplayTurns())
                .spillThresholdChars(base.spillThresholdChars())
                .spillKeepChars(base.spillKeepChars())
                .summarizeMaxInputChars(base.summarizeMaxInputChars())
                .summarizeMaxOutputChars(base.summarizeMaxOutputChars())
                .compactionMaxFailures(base.compactionMaxFailures())
                .minPrunableThresholdTokens(base.minPrunableThresholdTokens())
                .microProtectionThresholdTokens(base.microProtectionThresholdTokens())
                .skillListingBudgetRatio(base.skillListingBudgetRatio())
                .sessionIdleTtl(base.sessionIdleTtl())
                .sessionCacheMaxSize(base.sessionCacheMaxSize())
                .imageTokenEstimate(base.imageTokenEstimate())
                .contentRefTokenEstimate(base.contentRefTokenEstimate())
                .summarizeUserVerbatimChars(base.summarizeUserVerbatimChars())
                .attachmentMaxChars(base.attachmentMaxChars())
                .build();
    }

    @Bean("systemPrompt")
    public String systemPrompt(EonProperties properties, ResourceLoader resources) {
        String path = properties.context().systemPromptPath();
        Resource resource = resources.getResource("classpath:" + path);
        if (!resource.exists()) {
            throw new IllegalStateException("系统提示词不存在: " + path);
        }
        try (InputStream input = resource.getInputStream()) {
            String prompt = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            log.info("系统提示词加载完成: chars={}", prompt.length());
            return prompt;
        } catch (IOException e) {
            throw new IllegalStateException("系统提示词读取失败: " + path, e);
        }
    }
}