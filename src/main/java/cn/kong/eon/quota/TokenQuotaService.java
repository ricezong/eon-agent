package cn.kong.eon.quota;

import cn.kong.eon.config.TokenQuotaProperties;
import cn.kong.eon.quota.TokenQuotaRepository.AccountRow;
import cn.kong.eon.quota.admin.AdminUserDto;
import cn.kong.eon.quota.admin.LedgerPageDto;
import cn.kong.eon.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 用户额度服务：建户/查询/受理前可用性检查（fail-closed）/增量记账/管理员发放与重置。
 * 额度永久有效；耗尽拒新任务，账本不可用拒绝新任务避免失控消耗。
 */
@Service
public class TokenQuotaService {

    private final TokenQuotaRepository repository;
    private final TokenQuotaProperties properties;

    public TokenQuotaService(TokenQuotaRepository repository, TokenQuotaProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    public boolean isEnabled() {
        return properties.enabled();
    }

    public void ensureAccount(String userId) {
        repository.ensureAccount(userId);
    }

    /** 当前额度视图（缺省即建户）。 */
    public QuotaDto view(String userId) {
        repository.ensureAccount(userId);
        AccountRow account = repository.findAccount(userId).orElseThrow();
        return QuotaDto.of(account.totalQuotaTokens(), account.usedTokens());
    }

    /** 受理前检查：耗尽抛配置状态码（默认 402），账本不可用抛 503（fail-closed）。 */
    public void assertAvailable(String userId) {
        if (!isEnabled()) {
            return;
        }
        try {
            repository.ensureAccount(userId);
            AccountRow account = repository.findAccount(userId).orElseThrow();
            if (Math.max(0, account.totalQuotaTokens() - account.usedTokens()) <= 0) {
                throw new ApiException(HttpStatus.valueOf(properties.exhaustedStatus()),
                        "token_quota_exceeded", "Token 额度已用完，请联系管理员补充");
            }
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw ApiException.serviceUnavailable("quota_unavailable", "额度账本不可用，请稍后重试");
        }
    }

    /** 按会话累计用量增量记账（全口径，含压缩/摘要/回顾）。 */
    public void account(String userId, String sessionId, String runId, long inputTokens, long outputTokens) {
        if (!isEnabled()) {
            return;
        }
        repository.account(userId, sessionId, runId, inputTokens, outputTokens);
    }

    public void grant(String userId, long tokens, String operator, String reason) {
        repository.grant(userId, tokens, operator, reason);
    }

    public void resetUsed(String userId, String operator, String reason) {
        repository.resetUsed(userId, operator, reason);
    }

    /** 后管用户列表：按最近更新时间倒序，query 模糊匹配用户标识。 */
    public java.util.List<AdminUserDto> users(String query, int limit) {
        return repository.listAccounts(query, limit).stream().map(AdminUserDto::of).toList();
    }

    /** 消费流水分页。 */
    public LedgerPageDto ledger(String userId, Long cursor, int limit) {
        int pageSize = Math.max(1, Math.min(limit, 100));
        java.util.List<TokenQuotaRepository.LedgerRow> rows = repository.ledger(userId, cursor, pageSize);
        Long next = rows.isEmpty() || rows.size() < pageSize ? null : rows.get(rows.size() - 1).id();
        return new LedgerPageDto(rows, next);
    }

    /** 管理员审计日志。 */
    public java.util.List<TokenQuotaRepository.AuditRow> auditLogs(String userId, int limit) {
        return repository.auditLogs(userId, Math.max(1, Math.min(limit, 200)));
    }

    /** 对账：按流水重新汇总已消耗。 */
    public void reconcile(String userId) {
        repository.reconcile(userId);
    }
}