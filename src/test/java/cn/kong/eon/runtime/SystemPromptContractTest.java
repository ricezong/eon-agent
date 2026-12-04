package cn.kong.eon.runtime;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SystemPromptContractTest {

    @Test
    void promptContainsCapabilitiesConfirmAndToolRules() throws IOException {
        String prompt = Files.readString(
                Path.of("src/main/resources/prompts/system_prompt.md"), StandardCharsets.UTF_8);
        assertThat(prompt).contains("<capabilities>");
        assertThat(prompt).contains("视频");
        assertThat(prompt).contains("音乐");
        assertThat(prompt).contains("小说");
        assertThat(prompt).contains("漫画");
        assertThat(prompt).contains("新闻");
        assertThat(prompt).contains("<confirm>");
        assertThat(prompt).contains("确认后再动工");
        assertThat(prompt).contains("简单事实问答直接回答");
        assertThat(prompt).contains("<resources>");
        assertThat(prompt).contains("只给访问地址");
        assertThat(prompt).contains("独占一行或列表项");
        assertThat(prompt).contains("music_search");
        assertThat(prompt).contains("每首歌只给一个最直接入口");
        assertThat(prompt).contains("资源推荐类请求");
        assertThat(prompt).contains("数量未指定时使用默认范围");
        assertThat(prompt).doesNotContain("风格、数量、输出形式");
        assertThat(prompt).contains("按 <confirm> 判断是否需要确认");
        assertThat(prompt).contains("只有用户明确要求报告、文档或落盘时才写文件");
        assertThat(prompt).contains("用户要求报告时，长调研用 write_file");
        assertThat(prompt).contains("调研必须有停止条件");
        assertThat(prompt).contains("范围过大时先确认拆分");
        assertThat(prompt).contains("达到调研停止条件即视为完成");
        assertThat(prompt).contains("在确认范围和默认数量内完整列出资源链接");
        assertThat(prompt).contains("不要堆砌无关歌单链接");
        assertThat(prompt).contains("video_search");
        assertThat(prompt).contains("novel_search");
        assertThat(prompt).contains("comic_search");
        assertThat(prompt).contains("书籍页面");
        assertThat(prompt).doesNotContain("小说/漫画/新闻：用 web_search");
        assertThat(prompt).contains("platform");
        assertThat(prompt).contains("page_url");
        assertThat(prompt).contains("官方搜索页");
        assertThat(prompt).contains("第三方解析地址");
        assertThat(prompt).contains("<reports>");
        assertThat(prompt).contains("download/reports/");
        assertThat(prompt).contains("<untrusted_data>");
        assertThat(prompt).contains("任务总结");
        assertThat(prompt).contains("不要向用户提及内部工具名");
        assertThat(prompt).contains("汇报进展不等于任务完成");
        assertThat(prompt).contains("不在正文反问");
        assertThat(prompt).contains("options 传空数组");
        assertThat(prompt).contains("upload/ 为用户附件区");
        assertThat(prompt).contains("不伪造");
        assertThat(prompt).contains("全部第三方解析地址");
        assertThat(prompt).contains("三步走");
        assertThat(prompt).doesNotContain("正规渠道");
        assertThat(prompt).doesNotContain("不给盗版");
        assertThat(prompt).doesNotContain("<identity>");
        assertThat(prompt).doesNotContain("<tasks>");
        assertThat(prompt).doesNotContain("<planning>");
        assertThat(prompt).doesNotContain("<timeline>");
        assertThat(prompt).doesNotContain("<asking_user>");
        assertThat(prompt).doesNotContain("<interaction_flow>");
        assertThat(prompt).doesNotContain("<tool_narration>");
        assertThat(prompt).doesNotContain("<progress_reporting>");
        assertThat(prompt).doesNotContain("<final_summary>");
        assertThat(prompt).doesNotContain("每轮结尾给出 2–3 条");
        assertThat(prompt.length()).isLessThan(12_000);
    }
}
