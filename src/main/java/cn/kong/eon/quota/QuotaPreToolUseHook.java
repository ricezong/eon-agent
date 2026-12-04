package cn.kong.eon.quota;

import java.util.List;

import cn.kong.agent.engine.hook.HookResult;
import cn.kong.agent.engine.hook.PreToolUseHook;
import cn.kong.agent.engine.loop.LoopState;
import cn.kong.agent.engine.loop.TerminalReason;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.eon.storage.db.SessionRepository;
import org.springframework.stereotype.Component;

/**
 * 工具执行前额度闸：同步会话累计用量到用户账本，耗尽则停止当前任务（已生成内容保留）；
 * 记账失败亦停止，避免无记录消耗（fail-closed）。
 */
@Component
public class QuotaPreToolUseHook implements PreToolUseHook {

    private final TokenQuotaService quota;
    private final SessionRepository sessions;

    public QuotaPreToolUseHook(TokenQuotaService quota, SessionRepository sessions) {
        this.quota = quota;
        this.sessions = sessions;
    }

    @Override
    public HookResult beforeToolUse(LoopState state, List<ToolCall> calls) {
        if (!quota.isEnabled()) {
            return HookResult.ok();
        }
        String sessionId = state.sessionId();
        var row = sessions.findById(sessionId);
        if (row.isEmpty()) {
            return HookResult.ok();
        }
        String userId = row.get().userId();
        LlmUsage usage = state.session().state().totalUsage();
        try {
            quota.account(userId, sessionId, null, usage.inputTokens(), usage.outputTokens());
        } catch (RuntimeException e) {
            return HookResult.stop(TerminalReason.ERROR, "额度记账失败，已停止以避免无记录消耗");
        }
        if (quota.view(userId).exhausted()) {
            return HookResult.stop(TerminalReason.ABORTED, "Token 额度已用完");
        }
        return HookResult.ok();
    }
}