package cn.kong.eon.reader;

import cn.kong.app.engine.ReaderService;
import cn.kong.app.engine.dto.SearchResult;
import cn.kong.app.engine.dto.SourceInfo;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * ReaderService 单例的懒加载接入：首次搜索时才初始化引擎（扫描内置书源、初始化漫画源）。
 */
@Component
public class ReaderServiceGateway {

    /** 懒加载的引擎单例。 */
    private volatile ReaderService service;

    /**
     * 列出书源。
     *
     * @param comic true 为漫画源，false 为小说源
     * @return 书源信息
     */
    public List<SourceInfo> sources(boolean comic) {
        return comic ? engine().listComicSources() : engine().listNovelSources();
    }

    /**
     * 在指定书源内搜索关键词。
     *
     * @param keyword 书名或作者
     * @param source  书源简称
     * @return 原始搜索结果
     */
    public List<SearchResult> search(String keyword, String source) {
        return engine().search(keyword, source);
    }

    private ReaderService engine() {
        ReaderService current = service;
        if (current == null) {
            synchronized (this) {
                if (service == null) {
                    service = ReaderService.getInstance();
                }
                current = service;
            }
        }
        return current;
    }
}
