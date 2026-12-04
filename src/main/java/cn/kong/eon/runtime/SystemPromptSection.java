package cn.kong.eon.runtime;

import cn.kong.agent.engine.prompt.PromptSection;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 系统提示词段：稳定块，构成缓存前缀。
 */
@Component
public class SystemPromptSection implements PromptSection {

    private final String systemPrompt;

    public SystemPromptSection(@Qualifier("systemPrompt") String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    @Override
    public String label() {
        return "system";
    }

    @Override
    public int order() {
        return 0;
    }

    @Override
    public SystemBlock systemBlock() {
        return SystemBlock.STABLE;
    }

    @Override
    public String render(String sessionId) {
        return systemPrompt;
    }
}