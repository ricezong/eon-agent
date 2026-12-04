package cn.kong.eon.memory;

import cn.kong.agent.engine.prompt.PromptSection;
import cn.kong.eon.memory.MemoryStore;
import cn.kong.eon.storage.db.SessionRepository;
import org.springframework.stereotype.Component;

/**
 * 记忆段：只注入当前用户的长期记忆，并标注可能过时。
 */
@Component
public class MemorySection implements PromptSection {

    private final MemoryStore memories;
    private final SessionRepository sessions;

    public MemorySection(MemoryStore memories, SessionRepository sessions) {
        this.memories = memories;
        this.sessions = sessions;
    }

    @Override
    public String label() {
        return "memories";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public SystemBlock systemBlock() {
        return SystemBlock.DYNAMIC;
    }

    @Override
    public String render(String sessionId) {
        String userId = sessions.findById(sessionId)
                .map(SessionRepository.SessionRow::userId).orElse(null);
        if (userId == null) {
            return null;
        }
        var items = memories.list(userId);
        if (items.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("以下记忆可能过时或被用户纠正，与当前事实冲突时以当前为准。\n");
        for (var item : items) {
            sb.append("- [").append(item.id()).append("] ")
                    .append(item.content().replace("</memories>", "&lt;/memories>"))
                    .append("\n");
        }
        return sb.toString();
    }
}