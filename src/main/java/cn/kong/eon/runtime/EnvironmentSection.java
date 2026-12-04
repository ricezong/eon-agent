package cn.kong.eon.runtime;

import cn.kong.agent.engine.prompt.PromptSection;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 环境段：当前时间与工作区位置。
 */
@Component
public class EnvironmentSection implements PromptSection {

    private final PathWorkspace workspace;
    private final Clock clock;
    private final ZoneId zone;

    public EnvironmentSection(PathWorkspace workspace, Clock clock, EonProperties properties) {
        this.workspace = workspace;
        this.clock = clock;
        this.zone = ZoneId.of(properties.agent().timezone());
    }

    @Override
    public String label() {
        return "environment";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public SystemBlock systemBlock() {
        return SystemBlock.DYNAMIC;
    }

    @Override
    public String render(String sessionId) {
        String now = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(clock.instant().atZone(zone));
        String dir = workspace.downloadDir(sessionId).toString();
        return "当前时间: " + now + "\n工作区（可写）: " + dir;
    }
}