package cn.kong.eon.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Eon 外部配置。所有密钥只从环境变量注入；缺省值只覆盖非敏感行为参数。引擎行为参数见 agent.engine.*。
 */
@ConfigurationProperties(prefix = "eon")
public record EonProperties(
        Llm llm,
        WebSearch webSearch,
        Agent agent,
        Context context,
        Budget budget,
        Pool pool,
        Interaction interaction,
        Sse sse,
        Storage storage,
        Limits limits,
        Tools tools,
        Identity identity,
        Attachments attachments,
        Reader reader) {

    public EonProperties {
        llm = llm != null ? llm : new Llm(null, null, null, 0, 0, 0, 0);
        webSearch = webSearch != null ? webSearch : new WebSearch(null, 0, null, 0, null, null);
        agent = agent != null ? agent : new Agent(null);
        context = context != null ? context : new Context(null);
        budget = budget != null ? budget : new Budget(null);
        pool = pool != null ? pool : new Pool(0);
        interaction = interaction != null ? interaction : new Interaction(0);
        sse = sse != null ? sse : new Sse(0, 0, 0, 0, true);
        storage = storage != null ? storage : new Storage(null, null, null, true);
        limits = limits != null ? limits : new Limits(0, 0, 0, 0);
        tools = tools != null ? tools : new Tools(0, 0, null, null, null, null, null, null);
        identity = identity != null ? identity : new Identity(null, 0, 0, 0);
        attachments = attachments != null ? attachments : new Attachments(0, 0, 0, 0);
        reader = reader != null ? reader : new Reader(0, 0);
    }

    public record Llm(String baseUrl, String apiKey, String model, double temperature,
                      int timeoutSeconds, int connectTimeoutSeconds, int maxOutputTokens) {
        public Llm {
            temperature = temperature > 0 ? temperature : 0.7;
            timeoutSeconds = positive(timeoutSeconds, 300);
            connectTimeoutSeconds = positive(connectTimeoutSeconds, 10);
            maxOutputTokens = positive(maxOutputTokens, 12_000);
        }
    }

    public record WebSearch(String defaultSource, int topK, String recencyFilter, int timeoutSeconds,
                            Tavily tavily, Baidu baidu) {
        public WebSearch {
            defaultSource = blank(defaultSource) ? "tavily" : defaultSource;
            topK = positive(topK, 10);
            recencyFilter = blank(recencyFilter) ? null : recencyFilter; // 默认不限时效，利于完整历史脉络
            timeoutSeconds = positive(timeoutSeconds, 20);
            tavily = tavily != null ? tavily : new Tavily(null, null);
            baidu = baidu != null ? baidu : new Baidu(null, null, null);
        }

        /** Tavily 检索源：LLM 原生搜索，baseUrl 可配以便经代理转发。 */
        public record Tavily(String apiKey, String baseUrl) {
            public Tavily {
                baseUrl = blank(baseUrl) ? "https://api.tavily.com" : baseUrl;
            }
        }

        /** 百度千帆检索源：中文覆盖好。 */
        public record Baidu(String apiKey, String baseUrl, String searchSource) {
            public Baidu {
                baseUrl = blank(baseUrl) ? "https://qianfan.baidubce.com" : baseUrl;
                searchSource = blank(searchSource) ? "baidu_search_v2" : searchSource;
            }
        }
    }

    public record Agent(String timezone) {
        public Agent {
            timezone = blank(timezone) ? "Asia/Shanghai" : timezone;
        }
    }

    public record Context(String systemPromptPath) {
        public Context {
            systemPromptPath = blank(systemPromptPath) ? "prompts/system_prompt.md" : systemPromptPath;
        }
    }

    /**
     * @param maxTokens 会话累计 token 预算，≤0 不限
     */
    public record Budget(Long maxTokens) {
        public Budget {
            maxTokens = maxTokens == null ? 0L : maxTokens;
        }
    }

    public record Pool(int maxConcurrentTurns) {
        public Pool {
            maxConcurrentTurns = positive(maxConcurrentTurns, 8);
        }
    }

    public record Interaction(int timeoutSeconds) {
        public Interaction {
            timeoutSeconds = positive(timeoutSeconds, 600);
        }
    }

    public record Sse(int heartbeatSeconds, int replayBufferFrames, int emitterTimeoutMinutes,
                      int disconnectGraceSeconds, Boolean cancelOnDisconnect) {
        public Sse {
            heartbeatSeconds = positive(heartbeatSeconds, 15);
            replayBufferFrames = positive(replayBufferFrames, 2000);
            emitterTimeoutMinutes = positive(emitterTimeoutMinutes, 60);
            disconnectGraceSeconds = positive(disconnectGraceSeconds, 60);
            cancelOnDisconnect = cancelOnDisconnect == null || cancelOnDisconnect;
        }
    }

    public record Storage(String baseDir, String dbPath, String memoryDir, Boolean transcriptFsync) {
        public Storage {
            baseDir = blank(baseDir) ? "./home/workspace/sessions" : baseDir;
            dbPath = blank(dbPath) ? "./home/workspace/sessions/eon.db" : dbPath;
            memoryDir = blank(memoryDir) ? "./home/workspace/memories" : memoryDir;
            transcriptFsync = transcriptFsync == null || transcriptFsync;
        }
    }

    public record Limits(int maxMessageChars, int maxSteerChars,
                         int maxMemoryItems, int maxMemoryChars) {
        public Limits {
            maxMessageChars = positive(maxMessageChars, 8_000);
            maxSteerChars = positive(maxSteerChars, 8_000);
            maxMemoryItems = positive(maxMemoryItems, 200);
            maxMemoryChars = positive(maxMemoryChars, 4_000);
        }
    }

    /** 附件摄入限额：上传大小/降采样/单请求图片字节上限。 */
    public record Attachments(int imageMaxMb, int fileMaxMb, int downsampleMaxPx, int requestImageMaxMb) {
        public Attachments {
            imageMaxMb = positive(imageMaxMb, 5);
            fileMaxMb = positive(fileMaxMb, 50);
            downsampleMaxPx = positive(downsampleMaxPx, 2_048);
            requestImageMaxMb = positive(requestImageMaxMb, 20);
        }
    }

    /** 阅读引擎：小说/漫画搜索的总体超时与返回条数。 */
    public record Reader(int timeoutSeconds, int maxResults) {
        public Reader {
            timeoutSeconds = positive(timeoutSeconds, 10);
            maxResults = positive(maxResults, 20);
        }
    }

    public record Tools(int maxTools, int maxToolSchemaChars, WebFetch webFetch,
                        Download download, ReadFile readFile, WriteFile writeFile,
                        ListDir listDir, Proxy proxy) {
        public Tools {
            maxTools = positive(maxTools, 50);
            maxToolSchemaChars = positive(maxToolSchemaChars, 204_800);
            webFetch = webFetch != null ? webFetch : new WebFetch(0, 0, 0, 0, null, 0, 0);
            download = download != null ? download : new Download(0, 0);
            readFile = readFile != null ? readFile : new ReadFile(0);
            writeFile = writeFile != null ? writeFile : new WriteFile(0);
            listDir = listDir != null ? listDir : new ListDir(0);
            proxy = proxy != null ? proxy : new Proxy(null, 0);
        }
    }

    /** 工具 HTTP 代理：境外检索/抓取经此转发；host 空或 port≤0 表示直连。 */
    public record Proxy(String host, int port) {
        public Proxy {
            port = Math.max(port, 0);
        }

        /** 是否启用代理。 */
        public boolean enabled() {
            return host != null && !host.isBlank() && port > 0;
        }
    }

    public record WebFetch(int maxContentLength, int maxUrls,
                           int perUrlTimeoutSeconds, int totalTimeoutSeconds,
                           String userAgent, int maxRedirects, int retries) {
        public WebFetch {
            maxContentLength = positive(maxContentLength, 50_000);
            maxUrls = positive(maxUrls, 5);
            perUrlTimeoutSeconds = positive(perUrlTimeoutSeconds, 10);
            totalTimeoutSeconds = positive(totalTimeoutSeconds, 20);
            maxRedirects = positive(maxRedirects, 5);
            retries = Math.max(0, Math.min(retries, 3)); // 0 表示不重试，是合法取值
        }
    }

    public record Download(int maxFileSizeMb, int timeoutSeconds) {
        public Download {
            maxFileSizeMb = positive(maxFileSizeMb, 100);
            timeoutSeconds = positive(timeoutSeconds, 600);
        }
    }

    public record ReadFile(int maxFileSizeMb) {
        public ReadFile {
            maxFileSizeMb = positive(maxFileSizeMb, 20);
        }
    }

    public record WriteFile(int maxContentChars) {
        public WriteFile {
            maxContentChars = positive(maxContentChars, 1_000_000);
        }
    }

    public record ListDir(int maxEntries) {
        public ListDir {
            maxEntries = positive(maxEntries, 1_000);
        }
    }

    /** 扫码身份验签：远程调用 eon-scan 验签 identity token，结果按 token 有效期缓存。无需密钥。 */
    public record Identity(String baseUrl, int timeoutSeconds, int connectTimeoutSeconds, int cacheMaxSize) {
        public Identity {
            baseUrl = blank(baseUrl) ? "https://scan.kong.gz.cn" : baseUrl;
            timeoutSeconds = positive(timeoutSeconds, 5);
            connectTimeoutSeconds = positive(connectTimeoutSeconds, 2);
            cacheMaxSize = positive(cacheMaxSize, 10_000);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static int positive(int value, int fallback) {
        return value > 0 ? value : fallback;
    }
}