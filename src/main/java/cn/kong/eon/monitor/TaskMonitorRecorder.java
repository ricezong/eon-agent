package cn.kong.eon.monitor;

import java.util.List;

import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.eon.sse.HostEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 监控投影记录器：监听影响分类的工具完成、运行结束与压缩事件，递增版本并发布监控更新宿主事件。
 * 只携带版本与变化分类，完整投影由查询接口按需重建。
 */
@Component
public class TaskMonitorRecorder {

    private final TaskMonitorService service;
    private final ApplicationEventPublisher publisher;

    public TaskMonitorRecorder(TaskMonitorService service, ApplicationEventPublisher publisher) {
        this.service = service;
        this.publisher = publisher;
    }

    @EventListener
    public void onToolFinished(RuntimeEvent.ToolExecutionFinished event) {
        List<String> sections = switch (event.result().toolName()) {
            case "web_fetch" -> List.of("browsedPages");
            case "write_file", "download_file", "unzip_file" -> List.of("outputs");
            default -> null;
        };
        if (sections != null) {
            publish(event.sessionId(), sections);
        }
    }

    @EventListener
    public void onRunFinished(RuntimeEvent.RunFinished event) {
        publish(event.sessionId(), List.of("recap", "sources", "outputs", "browsedPages"));
    }

    @EventListener
    public void onCompactionApplied(RuntimeEvent.CompactionApplied event) {
        publish(event.sessionId(), List.of("recap"));
    }

    private void publish(String sessionId, List<String> sections) {
        long version = service.bump(sessionId);
        publisher.publishEvent(new HostEvent.MonitorUpdated(sessionId, version, sections));
    }
}