package cn.kong.eon.reader;

import cn.kong.app.engine.dto.SearchResult;
import cn.kong.eon.reader.ReaderSearchService.BookItem;
import cn.kong.eon.reader.ReaderSearchService.ReaderUnavailableException;
import cn.kong.eon.reader.ReaderSearchService.SearchOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static cn.kong.eon.reader.ReaderTestGateway.book;
import static cn.kong.eon.reader.ReaderTestGateway.novelSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReaderSearchServiceTest {

    private ReaderSearchService service;

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    private SearchOutcome search(ReaderTestGateway gateway, int timeoutSeconds, String keyword) {
        service = new ReaderSearchService(gateway, timeoutSeconds, 20);
        return service.searchNovel(keyword);
    }

    @Test
    void dedupesSameBookAcrossSourcesAndKeepsExactMatchFirst() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(
                novelSource("novel_1", "源一"), novelSource("novel_2", "源二")))
                .respond("novel_1", List.of(book("斗破苍穹外传", "天蚕土豆", "novel_1", "https://a/1")))
                .respond("novel_2", List.of(
                        book("斗破苍穹", "天蚕土豆", "novel_2", "https://b/1"),
                        book("斗破苍穹", "天蚕土豆", "novel_2", "https://b/2")));

        SearchOutcome outcome = search(gateway, 5, "斗破苍穹");

        assertThat(outcome.items()).extracting(BookItem::name)
                .containsExactly("斗破苍穹", "斗破苍穹外传");
        assertThat(outcome.items().get(0).bookUrl()).isEqualTo("https://b/1");
        assertThat(outcome.sourceCount()).isEqualTo(2);
        assertThat(outcome.failedSources()).isZero();
    }

    @Test
    void searchesSourcesSequentiallyToProtectEngineState() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(
                novelSource("novel_1", "源一"), novelSource("novel_2", "源二"), novelSource("novel_3", "源三")))
                .respond("novel_1", List.of(book("书一", "作者", "novel_1", "https://a/1")))
                .respond("novel_2", List.of(book("书二", "作者", "novel_2", "https://a/2")))
                .respond("novel_3", List.of(book("书三", "作者", "novel_3", "https://a/3")))
                .delay("novel_1", 100)
                .delay("novel_2", 100)
                .delay("novel_3", 100);

        SearchOutcome outcome = search(gateway, 5, "书");

        assertThat(outcome.items()).hasSize(3);
        assertThat(gateway.maxConcurrentSearches()).isEqualTo(1);
    }

    @Test
    void limitsResultsToConfiguredMaximum() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(novelSource("novel_1", "源一")))
                .respond("novel_1", List.of(
                        book("书一", "作者", "novel_1", "https://a/1"),
                        book("书二", "作者", "novel_1", "https://a/2"),
                        book("书三", "作者", "novel_1", "https://a/3"),
                        book("书四", "作者", "novel_1", "https://a/4")));

        service = new ReaderSearchService(gateway, 5, 2);
        SearchOutcome outcome = service.searchNovel("书");

        assertThat(outcome.items()).hasSize(2);
    }

    @Test
    void returnsPartialResultsWhenOneSourceFails() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(
                novelSource("novel_1", "源一"), novelSource("novel_2", "源二")))
                .respond("novel_1", List.of(book("书一", "作者", "novel_1", "https://a/1")))
                .fail("novel_2", new IllegalStateException("源二不可用"));

        SearchOutcome outcome = search(gateway, 5, "书");

        assertThat(outcome.items()).hasSize(1);
        assertThat(outcome.failedSources()).isEqualTo(1);
        assertThat(outcome.timedOut()).isFalse();
    }

    @Test
    void returnsPartialResultsWhenOneSourceTimesOut() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(
                novelSource("novel_1", "源一"), novelSource("novel_2", "慢源")))
                .respond("novel_1", List.of(book("书一", "作者", "novel_1", "https://a/1")))
                .delay("novel_2", 5_000);

        long start = System.currentTimeMillis();
        SearchOutcome outcome = search(gateway, 1, "书");
        long elapsed = System.currentTimeMillis() - start;

        assertThat(outcome.items()).extracting(BookItem::name).containsExactly("书一");
        assertThat(outcome.timedOut()).isTrue();
        assertThat(elapsed).isLessThan(4_000);
    }

    @Test
    void reportsAllSourcesFailed() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(
                novelSource("novel_1", "源一"), novelSource("novel_2", "源二")))
                .fail("novel_1", new IllegalStateException("一"))
                .fail("novel_2", new IllegalStateException("二"));

        SearchOutcome outcome = search(gateway, 5, "书");

        assertThat(outcome.items()).isEmpty();
        assertThat(outcome.failedSources()).isEqualTo(2);
    }

    @Test
    void returnsEmptyOutcomeWhenNoSources() {
        SearchOutcome outcome = search(new ReaderTestGateway(List.of()), 5, "书");

        assertThat(outcome.items()).isEmpty();
        assertThat(outcome.sourceCount()).isZero();
    }

    @Test
    void wrapsEngineInitializationFailure() {
        ReaderTestGateway gateway = new ReaderTestGateway(List.of()) {
            @Override
            public List<cn.kong.app.engine.dto.SourceInfo> sources(boolean comic) {
                throw new IllegalStateException("源加载失败");
            }
        };
        service = new ReaderSearchService(gateway, 5, 20);

        assertThatThrownBy(() -> service.searchNovel("书"))
                .isInstanceOf(ReaderUnavailableException.class)
                .hasMessageContaining("初始化失败");
    }

    @Test
    void skipsResultsWithoutBookUrlOrName() {
        SearchResult noUrl = book("无地址", "作者", "novel_1", "");
        SearchResult noName = book("", "作者", "novel_1", "https://a/2");
        ReaderTestGateway gateway = new ReaderTestGateway(List.of(novelSource("novel_1", "源一")))
                .respond("novel_1", List.of(noUrl, noName,
                        book("正常", "作者", "novel_1", "https://a/3")));

        SearchOutcome outcome = search(gateway, 5, "书");

        assertThat(outcome.items()).extracting(BookItem::name).containsExactly("正常");
    }
}
