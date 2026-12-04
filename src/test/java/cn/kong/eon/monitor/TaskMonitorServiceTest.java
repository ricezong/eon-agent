package cn.kong.eon.monitor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import cn.kong.agent.engine.msg.ChatMsg;
import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.transcript.TranscriptPort;
import cn.kong.eon.session.SessionService;
import cn.kong.eon.storage.artifact.PathWorkspace;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.tool.ToolViews;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 监控投影集成测试（真实 transcript + 工作区）：来源读 content 引用并对账、产出读 file_output 并对账、
 * 网页查询读 fetch_results、版本递增触发重建。
 */
@SpringBootTest
@ActiveProfiles("test")
class TaskMonitorServiceTest {

    @Autowired
    private TaskMonitorService monitor;
    @Autowired
    private TranscriptPort transcript;
    @Autowired
    private SessionService sessionService;
    @Autowired
    private PathWorkspace workspace;
    @Autowired
    private ObjectMapper mapper;

    private String newSession() {
        SessionRepository.SessionRow row = sessionService.create("monitor-u-" + UUID.randomUUID(), "监控测试");
        return row.id();
    }

    @Test
    void projectsSourcesOutputsAndBrowsedPages() throws Exception {
        String userId = "monitor-u-" + UUID.randomUUID();
        String sid = sessionService.create(userId, "监控测试").id();

        Path upload = workspace.resolveIngest(sid, "note.txt");
        Files.createDirectories(upload.getParent());
        Files.writeString(upload, "材料正文");
        ContentRef ref = new ContentRef(ContentKind.FILE, upload.toString(), "text/plain", 12, "note.txt");
        transcript.append(sid, ChatMsg.user("看材料", List.of(ref)));

        Path out = workspace.resolveWritable(sid, "download/report.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, "报告");
        transcript.append(sid, ChatMsg.toolResult("call-1", "write_file", "已写入",
                ToolViews.fileOutput(mapper, "download/report.md", "report.md", 6, "text/markdown", "write")));

        transcript.append(sid, ChatMsg.toolResult("call-2", "web_fetch", "已抓取",
                ToolViews.fetch(mapper, List.of(new ToolViews.FetchItem("https://x.com/a", "x.com", true, 100, null)))));

        TaskMonitorDto dto = monitor.project(userId, sid);
        assertEquals(1, dto.sources().size());
        assertEquals("note.txt", dto.sources().get(0).name());
        assertEquals("upload/note.txt", dto.sources().get(0).path());
        assertTrue(dto.sources().get(0).available());
        assertEquals(1, dto.outputs().size());
        assertEquals("download/report.md", dto.outputs().get(0).path());
        assertEquals("write", dto.outputs().get(0).action());
        assertTrue(dto.outputs().get(0).available());
        assertEquals(1, dto.browsedPages().size());
        assertEquals("x.com", dto.browsedPages().get(0).host());
        assertTrue(dto.browsedPages().get(0).ok());
    }

    @Test
    void deletedOutputMarkedUnavailable() throws Exception {
        String userId = "monitor-u-" + UUID.randomUUID();
        String sid = sessionService.create(userId, "监控测试").id();
        transcript.append(sid, ChatMsg.toolResult("call-1", "write_file", "已写入",
                ToolViews.fileOutput(mapper, "download/gone.md", "gone.md", 6, "text/markdown", "write")));
        TaskMonitorDto dto = monitor.project(userId, sid);
        assertEquals(1, dto.outputs().size());
        assertFalse(dto.outputs().get(0).available());
    }

    @Test
    void bumpInvalidatesCache() throws Exception {
        String userId = "monitor-u-" + UUID.randomUUID();
        String sid = sessionService.create(userId, "监控测试").id();
        TaskMonitorDto first = monitor.project(userId, sid);
        assertEquals(0, first.outputs().size());
        transcript.append(sid, ChatMsg.toolResult("call-1", "write_file", "已写入",
                ToolViews.fileOutput(mapper, "download/gone.md", "gone.md", 6, "text/markdown", "write")));
        // 版本未变命中缓存
        assertEquals(0, monitor.project(userId, sid).outputs().size());
        long version = monitor.bump(sid);
        TaskMonitorDto rebuilt = monitor.project(userId, sid);
        assertEquals(version, rebuilt.version());
        assertEquals(1, rebuilt.outputs().size());
    }
}