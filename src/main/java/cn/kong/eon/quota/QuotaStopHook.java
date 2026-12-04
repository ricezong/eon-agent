package cn.kong.eon.quota;

import cn.kong.agent.engine.hook.HookResult;
import cn.kong.agent.engine.hook.StopHook;
import cn.kong.agent.engine.loop.LoopState;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.eon.storage.db.SessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 循环将停时额度对账：同步末次用量，但允许已生成的最终回答返回（不终止）；
 * 下次新任务由受理前检查拒绝。记账失败尽力而为，终态监听再补齐。
 */
@Component
public class QuotaStopHook implements StopHook {

    private static final Logger log = LoggerFactory.getLogger(QuotaStopHook.class);

    private final TokenQuotaService quota;
    private final SessionRepository sessions;

    public QuotaStopHook(TokenQuotaService quota, SessionRepository sessions) {
        this.quota = quota;
        this.sessions = sessions;
    }

    @Override
    public HookResult onStop(LoopState state) {
        if (!quota.isEnabled()) {
            return HookResult.ok();
        }
        var row = sessions.findById(state.sessionId());
        if (row.isEmpty()) {
            return HookResult.ok();
        }
        LlmUsage usage = state.session().state().totalUsage();
        try {
            quota.account(row.get().userId(), state.sessionId(), null, usage.inputTokens(), usage.outputTokens());
        } catch (RuntimeException e) {
            log.warn("额度末次记账失败 session={}: {}", state.sessionId(), e.getMessage());
        }
        return HookResult.ok();
    }
}