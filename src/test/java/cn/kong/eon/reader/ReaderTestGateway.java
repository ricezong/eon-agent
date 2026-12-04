package cn.kong.eon.reader;

import cn.kong.app.engine.dto.SearchResult;
import cn.kong.app.engine.dto.SourceInfo;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用阅读引擎：按书源返回预置结果、异常或延迟，不访问真实引擎与网络。
 */
public class ReaderTestGateway extends ReaderServiceGateway {

    private final List<SourceInfo> sources;
    private final Map<String, List<SearchResult>> responses = new ConcurrentHashMap<>();
    private final Map<String, RuntimeException> failures = new ConcurrentHashMap<>();
    private final Map<String, Long> delays = new ConcurrentHashMap<>();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger maxActive = new AtomicInteger();

    public ReaderTestGateway(List<SourceInfo> sources) {
        this.sources = List.copyOf(sources);
    }

    /** 同时执行搜索的最大数量，用于验证串行行为。 */
    public int maxConcurrentSearches() {
        return maxActive.get();
    }

    public ReaderTestGateway respond(String source, List<SearchResult> books) {
        responses.put(source, List.copyOf(books));
        return this;
    }

    public ReaderTestGateway fail(String source, RuntimeException error) {
        failures.put(source, error);
        return this;
    }

    public ReaderTestGateway delay(String source, long millis) {
        delays.put(source, millis);
        return this;
    }

    @Override
    public List<SourceInfo> sources(boolean comic) {
        return sources;
    }

    @Override
    public List<SearchResult> search(String keyword, String source) {
        active.incrementAndGet();
        maxActive.accumulateAndGet(active.get(), Math::max);
        try {
            long delay = delays.getOrDefault(source, 0L);
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }
            RuntimeException error = failures.get(source);
            if (error != null) {
                throw error;
            }
            return responses.getOrDefault(source, List.of());
        } finally {
            active.decrementAndGet();
        }
    }

    /** 小说源。 */
    public static SourceInfo novelSource(String key, String name) {
        return new SourceInfo(key, name, 0, "小说");
    }

    /** 漫画源。 */
    public static SourceInfo comicSource(String key, String name) {
        return new SourceInfo(key, name, 2, "漫画");
    }

    /** 构造搜索结果。 */
    public static SearchResult book(String name, String author, String source, String url) {
        return book(name, author, source, source, url);
    }

    /** 构造带书源显示名的搜索结果。 */
    public static SearchResult book(String name, String author, String source, String sourceName, String url) {
        SearchResult result = new SearchResult();
        result.setName(name);
        result.setAuthor(author);
        result.setSource(source);
        result.setSourceName(sourceName);
        result.setBookUrl(url);
        result.setIntro(name + "简介");
        result.setWordCount("100万字");
        result.setLatestChapterTitle("最新章节");
        result.setType(0);
        return result;
    }
}
