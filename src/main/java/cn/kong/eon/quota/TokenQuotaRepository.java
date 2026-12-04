package cn.kong.eon.quota;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import cn.kong.eon.config.TokenQuotaProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 额度账户仓储：账户/流水/检查点/审计。记账以会话累计用量为权威，按检查点增量幂等扣减；
 * 单事务内插流水＋原子增已用＋推进检查点，(session_id,checkpoint) 唯一索引防重。
 */
@Repository
public class TokenQuotaRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final long defaultTokens;

    public TokenQuotaRepository(JdbcTemplate jdbc, TokenQuotaProperties properties) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        this.defaultTokens = properties.defaultTokens();
    }

    /** 账户行：总额度与已消耗。 */
    public record AccountRow(String userId, long totalQuotaTokens, long usedTokens) {
    }

    /** 消费流水行。 */
    public record LedgerRow(long id, String sessionId, String runId, long inputTokens,
                            long outputTokens, long totalTokens, Instant createdAt) {
    }

    /** 管理员审计行。 */
    public record AuditRow(long id, String operator, String action, long amountTokens,
                           long beforeQuota, long afterQuota, String reason, Instant createdAt) {
    }

    private static final RowMapper<LedgerRow> LEDGER_MAPPER = (rs, i) -> new LedgerRow(
            rs.getLong("id"), rs.getString("session_id"), rs.getString("run_id"),
            rs.getLong("input_tokens"), rs.getLong("output_tokens"), rs.getLong("total_tokens"),
            Instant.ofEpochMilli(rs.getLong("created_at")));

    /** 缺省即建账户（幂等）。 */
    public void ensureAccount(String userId) {
        long now = System.currentTimeMillis();
        jdbc.update("""
                INSERT OR IGNORE INTO user_token_accounts
                    (user_id, total_quota_tokens, used_tokens, version, created_at, updated_at)
                VALUES (?, ?, 0, 0, ?, ?)
                """, userId, defaultTokens, now, now);
    }

    /** 账户列表：按最近更新时间倒序，query 按用户标识模糊匹配。 */
    public List<AccountRow> listAccounts(String query, int limit) {
        String keyword = query == null ? "" : query.trim();
        // 转义 LIKE 通配符，避免 % 或 _ 被当作模式
        String escaped = keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return jdbc.query("""
                SELECT user_id, total_quota_tokens, used_tokens
                FROM user_token_accounts
                WHERE (? = '' OR user_id LIKE ? ESCAPE '\\')
                ORDER BY updated_at DESC
                LIMIT ?
                """,
                (rs, i) -> new AccountRow(rs.getString("user_id"),
                        rs.getLong("total_quota_tokens"), rs.getLong("used_tokens")),
                keyword, "%" + escaped + "%", limit);
    }

    public Optional<AccountRow> findAccount(String userId) {
        return jdbc.query("""
                SELECT user_id, total_quota_tokens, used_tokens FROM user_token_accounts WHERE user_id = ?
                """,
                (rs, i) -> new AccountRow(rs.getString("user_id"),
                        rs.getLong("total_quota_tokens"), rs.getLong("used_tokens")),
                userId).stream().findFirst();
    }

    /**
     * 按会话累计用量增量记账（幂等）。current 为权威累计输入/输出；
     * delta≤0 跳过；同检查点已记账则唯一索引兜底跳过。
     */
    public void account(String userId, String sessionId, String runId, long currentInput, long currentOutput) {
        tx.executeWithoutResult(status -> {
            ensureAccount(userId);
            long[] last = checkpoint(sessionId);
            long deltaIn = currentInput - last[0];
            long deltaOut = currentOutput - last[1];
            long deltaTotal = deltaIn + deltaOut;
            if (deltaTotal <= 0) {
                return;
            }
            long checkpoint = currentInput + currentOutput;
            long now = System.currentTimeMillis();
            try {
                jdbc.update("""
                        INSERT INTO token_usage_ledger
                            (user_id, session_id, run_id, checkpoint, input_tokens, output_tokens, total_tokens, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """, userId, sessionId, runId, checkpoint, deltaIn, deltaOut, deltaTotal, now);
            } catch (DuplicateKeyException e) {
                return; // 同检查点已记账，幂等跳过
            }
            jdbc.update("""
                    UPDATE user_token_accounts
                    SET used_tokens = used_tokens + ?, version = version + 1, updated_at = ?
                    WHERE user_id = ?
                    """, deltaTotal, now, userId);
            jdbc.update("""
                    INSERT INTO session_token_checkpoints
                        (session_id, last_accounted_input, last_accounted_output, updated_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(session_id) DO UPDATE SET
                        last_accounted_input = excluded.last_accounted_input,
                        last_accounted_output = excluded.last_accounted_output,
                        updated_at = excluded.updated_at
                    """, sessionId, currentInput, currentOutput, now);
        });
    }

    /** 管理员发放：总额度增量，已消耗不变，写审计。 */
    public void grant(String userId, long tokens, String operator, String reason) {
        tx.executeWithoutResult(status -> {
            ensureAccount(userId);
            AccountRow account = findAccount(userId).orElseThrow();
            long before = account.totalQuotaTokens();
            long after = before + tokens;
            long now = System.currentTimeMillis();
            jdbc.update("""
                    UPDATE user_token_accounts
                    SET total_quota_tokens = ?, version = version + 1, updated_at = ? WHERE user_id = ?
                    """, after, now, userId);
            audit(userId, operator, "grant", tokens, before, after, reason, now);
        });
    }

    /** 管理员重置已消耗（保留流水与审计）。 */
    public void resetUsed(String userId, String operator, String reason) {
        tx.executeWithoutResult(status -> {
            ensureAccount(userId);
            AccountRow account = findAccount(userId).orElseThrow();
            long now = System.currentTimeMillis();
            jdbc.update("""
                    UPDATE user_token_accounts SET used_tokens = 0, version = version + 1, updated_at = ?
                    WHERE user_id = ?
                    """, now, userId);
            audit(userId, operator, "reset", account.usedTokens(), account.totalQuotaTokens(),
                    account.totalQuotaTokens(), reason, now);
        });
    }

    /** 消费流水分页（按流水 id 倒序，游标为上一页末条 id）。 */
    public List<LedgerRow> ledger(String userId, Long cursor, int limit) {
        if (cursor == null) {
            return jdbc.query("""
                    SELECT id, session_id, run_id, input_tokens, output_tokens, total_tokens, created_at
                    FROM token_usage_ledger WHERE user_id = ? ORDER BY id DESC LIMIT ?
                    """, LEDGER_MAPPER, userId, limit);
        }
        return jdbc.query("""
                SELECT id, session_id, run_id, input_tokens, output_tokens, total_tokens, created_at
                FROM token_usage_ledger WHERE user_id = ? AND id < ? ORDER BY id DESC LIMIT ?
                """, LEDGER_MAPPER, userId, cursor, limit);
    }

    /** 管理员审计日志（按 id 倒序）。 */
    public List<AuditRow> auditLogs(String userId, int limit) {
        return jdbc.query("""
                SELECT id, operator, action, amount_tokens, before_quota, after_quota, reason, created_at
                FROM token_quota_admin_logs WHERE user_id = ? ORDER BY id DESC LIMIT ?
                """,
                (rs, i) -> new AuditRow(rs.getLong("id"), rs.getString("operator"), rs.getString("action"),
                        rs.getLong("amount_tokens"), rs.getLong("before_quota"), rs.getLong("after_quota"),
                        rs.getString("reason"), Instant.ofEpochMilli(rs.getLong("created_at"))),
                userId, limit);
    }

    /** 对账：按流水重新汇总已消耗，修复流水与汇总不一致。 */
    public void reconcile(String userId) {
        ensureAccount(userId);
        long now = System.currentTimeMillis();
        jdbc.update("""
                UPDATE user_token_accounts
                SET used_tokens = (SELECT COALESCE(SUM(total_tokens), 0) FROM token_usage_ledger WHERE user_id = ?),
                    version = version + 1, updated_at = ?
                WHERE user_id = ?
                """, userId, now, userId);
    }

    private void audit(String userId, String operator, String action, long amount,
                       long before, long after, String reason, long now) {
        jdbc.update("""
                INSERT INTO token_quota_admin_logs
                    (user_id, operator, action, amount_tokens, before_quota, after_quota, reason, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, userId, operator, action, amount, before, after, reason, now);
    }

    private long[] checkpoint(String sessionId) {
        List<long[]> rows = jdbc.query("""
                SELECT last_accounted_input, last_accounted_output FROM session_token_checkpoints WHERE session_id = ?
                """,
                (rs, i) -> new long[]{rs.getLong("last_accounted_input"), rs.getLong("last_accounted_output")},
                sessionId);
        return rows.isEmpty() ? new long[]{0, 0} : rows.get(0);
    }
}