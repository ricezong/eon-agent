package cn.kong.eon.quota;

import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.eon.storage.db.SessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 运行结束额度对账：补齐可能遗漏的用量（含压缩/摘要/回顾全口径），持久化账本供重启续账。
 */
@Component
public class QuotaReconcileListener {

    private static final Logger log = LoggerFactory.getLogger(QuotaReconcileListener.class);

    private final TokenQuotaService quota;
    private final SessionRepository sessions;

    public QuotaReconcileListener(TokenQuotaService quota, SessionRepository sessions) {
        this.quota = quota;
        this.sessions = sessions;
    }

    @EventListener
    public void onRunFinished(RuntimeEvent.RunFinished event) {
        if (!quota.isEnabled()) {
            return;
        }
        var row = sessions.findById(event.sessionId());
        if (row.isEmpty()) {
            return;
        }
        LlmUsage usage = event.totalUsage();
        try {
            quota.account(row.get().userId(), event.sessionId(), null, usage.inputTokens(), usage.outputTokens());
        } catch (RuntimeException e) {
            log.warn("额度终态对账失败 session={}: {}", event.sessionId(), e.getMessage());
        }
    }
}