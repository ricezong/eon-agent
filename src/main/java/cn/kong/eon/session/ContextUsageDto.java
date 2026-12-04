package cn.kong.eon.session;

import cn.kong.agent.engine.budget.ContextAccount;

/**
 * 上下文用量视图；字段由 Jackson SNAKE_CASE 输出。
 */
public record ContextUsageDto(long usableInput, long autoCompactThreshold,
                              long systemPromptTokens, long toolSchemaTokens,
                              long messageTokens, long attachmentTokens,
                              long usedInputTokens, long freeTokens) {

    public static ContextUsageDto from(ContextAccount account) {
        return new ContextUsageDto(account.usableInput(), account.autoCompactThreshold(),
                account.systemPromptTokens(), account.toolSchemaTokens(), account.messageTokens(),
                account.attachmentTokens(), account.total(), account.freeSpace());
    }
}
