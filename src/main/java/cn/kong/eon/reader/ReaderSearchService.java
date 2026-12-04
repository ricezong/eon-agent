package cn.kong.eon.reader;

import cn.kong.app.engine.dto.SearchResult;
import cn.kong.app.engine.dto.SourceInfo;
import cn.kong.eon.config.EonProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 小说/漫画搜索编排：按书源顺序搜索、总体超时保留部分结果、按书名+作者去重并排序。
 * <p>
 * reader-engine 的全局缓存不是线程安全的，所有引擎调用都经单线程池串行执行。
 */
@Service
public class ReaderSearchService {

    private static final Logger log = LoggerFactory.getLogger(ReaderSearchService.class);

    /** 引擎接入：懒加载 ReaderService 单例。 */
    private final ReaderServiceGateway gateway;
    /** 搜索总体超时（秒）。 */
    private final int timeoutSeconds;
    /** 去重后的返回上限。 */
    private final int maxResults;
    /** 串行执行书源搜索的线程池。 */
    private final ExecutorService pool;

    @Autowired
    public ReaderSearchService(ReaderServiceGateway gateway, EonProperties properties) {
        this(gateway, properties.reader().timeoutSeconds(), properties.reader().maxResults());
    }

    public ReaderSearchService(ReaderServiceGateway gateway, int timeoutSeconds, int maxResults) {
        this.gateway = gateway;
        this.timeoutSeconds = Math.max(1, timeoutSeconds);
        this.maxResults = Math.max(1, maxResults);
        this.pool = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "reader-search");
            thread.setDaemon(true);
            return thread;
        });
    }

    public SearchOutcome searchNovel(String keyword) {
        return search(false, keyword);
    }

    public SearchOutcome searchComic(String keyword) {
        return search(true, keyword);
    }

    @PreDestroy
    public void shutdown() {
        pool.shutdownNow();
    }

    private SearchOutcome search(boolean comic, String keyword) {
        long start = System.currentTimeMillis();
        List<SourceInfo> sources;
        try {
            sources = gateway.sources(comic);
        } catch (RuntimeException e) {
            throw new ReaderUnavailableException("阅读引擎初始化失败", e);
        }
        if (sources == null || sources.isEmpty()) {
            return new SearchOutcome(List.of(), 0, 0, false, 0);
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        List<SearchResult> raw = new ArrayList<>();
        int failed = 0;
        boolean timedOut = false;
        for (SourceInfo source : sources) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                timedOut = true;
                break;
            }
            Future<SourceHits> future;
            try {
                future = pool.submit(() -> searchSource(keyword, source.getSource()));
            } catch (RejectedExecutionException e) {
                throw new ReaderUnavailableException("搜索线程池已关闭", e);
            }
            try {
                SourceHits hits = future.get(remaining, TimeUnit.NANOSECONDS);
                if (hits.error() != null) {
                    failed++;
                    log.debug("书源搜索失败 source={}: {}", hits.error().getClass().getSimpleName(),
                            hits.error().getMessage());
                } else {
                    raw.addAll(hits.results());
                }
            } catch (TimeoutException e) {
                timedOut = true;
                future.cancel(true);
                break;
            } catch (CancellationException e) {
                timedOut = true;
                break;
            } catch (ExecutionException e) {
                failed++;
                log.debug("书源搜索异常: {}", e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                throw new ReaderUnavailableException("搜索被中断", e);
            }
        }

        List<BookItem> items = select(raw, keyword);
        long elapsed = System.currentTimeMillis() - start;
        log.info("阅读搜索 type={} sources={} results={} failed={} timedOut={} costMs={}",
                comic ? "comic" : "novel", sources.size(), items.size(), failed, timedOut, elapsed);
        return new SearchOutcome(items, sources.size(), failed, timedOut, elapsed);
    }

    /** 单源搜索任务：异常作为结果返回，不打断整体搜索。 */
    private SourceHits searchSource(String keyword, String sourceKey) {
        try {
            List<SearchResult> results = gateway.search(keyword, sourceKey);
            return new SourceHits(results == null ? List.of() : results, null);
        } catch (RuntimeException e) {
            return new SourceHits(List.of(), e);
        }
    }

    // 先按关键词匹配度排序，再按书名+作者去重，最后截断
    private List<BookItem> select(List<SearchResult> raw, String keyword) {
        String needle = normalize(keyword);
        List<SearchResult> ranked = raw.stream()
                .filter(result -> result != null && !blank(result.getName()) && !blank(result.getBookUrl()))
                .sorted(Comparator
                        .comparingInt((SearchResult result) -> score(needle, result))
                        .thenComparingInt(result -> result.getName().length())
                        .thenComparing(result -> normalize(result.getSourceName())))
                .toList();
        Map<String, SearchResult> unique = new LinkedHashMap<>();
        for (SearchResult result : ranked) {
            if (unique.size() >= maxResults) {
                break;
            }
            unique.putIfAbsent(uniqueKey(result), result);
        }
        List<BookItem> items = new ArrayList<>(unique.size());
        for (SearchResult result : unique.values()) {
            items.add(new BookItem(result.getName().strip(), safe(result.getAuthor()),
                    safe(result.getSourceName()), result.getBookUrl(),
                    safe(result.getIntro()), safe(result.getWordCount()),
                    safe(result.getLatestChapterTitle())));
        }
        return List.copyOf(items);
    }

    private static int score(String needle, SearchResult result) {
        String name = normalize(result.getName());
        if (name.equals(needle)) {
            return 0;
        }
        if (name.startsWith(needle)) {
            return 1;
        }
        if (name.contains(needle)) {
            return 2;
        }
        String author = normalize(result.getAuthor());
        return !author.isEmpty() && author.contains(needle) ? 3 : 4;
    }

    private static String uniqueKey(SearchResult result) {
        return normalize(result.getName()) + "|" + normalize(result.getAuthor());
    }

    private static String normalize(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s\\u3000]+", "");
    }

    private static String safe(String value) {
        return value == null ? "" : value.strip();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 搜索汇总结果。
     *
     * @param items         去重排序后的结果
     * @param sourceCount   参与搜索的书源数
     * @param failedSources 失败的书源数
     * @param timedOut      是否有书源超时
     * @param elapsedMillis 总耗时
     */
    public record SearchOutcome(List<BookItem> items, int sourceCount, int failedSources,
                                boolean timedOut, long elapsedMillis) {
    }

    /**
     * 单本书的搜索结果：书名、作者、书源名、详情页、简介、字数、最新章节。
     */
    public record BookItem(String name, String author, String sourceName, String bookUrl,
                           String intro, String wordCount, String latestChapterTitle) {
    }

    /** 阅读引擎不可用或搜索被中断。 */
    public static final class ReaderUnavailableException extends RuntimeException {

        public ReaderUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 单个书源的搜索结果或异常。 */
    private record SourceHits(List<SearchResult> results, RuntimeException error) {
    }
}
