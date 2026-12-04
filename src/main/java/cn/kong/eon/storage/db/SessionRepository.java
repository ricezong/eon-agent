package cn.kong.eon.storage.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * 会话索引仓储。时间以 epoch 毫秒存储，游标由 (last_active_at, id) 编码，保证稳定分页。
 */
@Repository
public class SessionRepository {

    private static final RowMapper<SessionRow> ROW_MAPPER = (rs, rowNum) -> new SessionRow(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("title"),
            Instant.ofEpochMilli(rs.getLong("created_at")),
            Instant.ofEpochMilli(rs.getLong("last_active_at")),
            rs.getInt("message_count"));

    private final JdbcTemplate jdbc;

    public SessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public SessionRow create(String id, String userId, String title) {
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO chat_sessions(id, user_id, title, created_at, last_active_at, message_count) "
                        + "VALUES (?, ?, ?, ?, ?, 0)",
                id, userId, title, now, now);
        return find(userId, id).orElseThrow();
    }

    public Optional<SessionRow> find(String userId, String id) {
        return jdbc.query("""
                        SELECT id, user_id, title, created_at, last_active_at, message_count
                        FROM chat_sessions WHERE id = ? AND user_id = ?
                        """,
                ROW_MAPPER, id, userId).stream().findFirst();
    }

    public Optional<SessionRow> findById(String id) {
        return jdbc.query("""
                        SELECT id, user_id, title, created_at, last_active_at, message_count
                        FROM chat_sessions WHERE id = ?
                        """,
                ROW_MAPPER, id).stream().findFirst();
    }

    public List<SessionRow> list(String userId, int limit, String cursor) {
        Cursor decoded = Cursor.decode(cursor);
        if (decoded == null) {
            return jdbc.query("""
                            SELECT id, user_id, title, created_at, last_active_at, message_count
                            FROM chat_sessions WHERE user_id = ?
                            ORDER BY last_active_at DESC, id DESC LIMIT ?
                            """,
                    ROW_MAPPER, userId, limit);
        }
        return jdbc.query("""
                        SELECT id, user_id, title, created_at, last_active_at, message_count
                        FROM chat_sessions
                        WHERE user_id = ?
                          AND (last_active_at < ? OR (last_active_at = ? AND id < ?))
                        ORDER BY last_active_at DESC, id DESC LIMIT ?
                        """,
                ROW_MAPPER, userId, decoded.lastActiveAt(), decoded.lastActiveAt(), decoded.id(), limit);
    }

    public void touch(String userId, String id, int messageDelta) {
        jdbc.update("""
                        UPDATE chat_sessions SET last_active_at = ?, message_count = message_count + ?
                        WHERE id = ? AND user_id = ?
                        """,
                System.currentTimeMillis(), messageDelta, id, userId);
    }

    public boolean delete(String userId, String id) {
        return jdbc.update("DELETE FROM chat_sessions WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    public static String nextCursor(List<SessionRow> rows, int limit) {
        if (rows.size() < limit || rows.isEmpty()) {
            return null;
        }
        SessionRow last = rows.get(rows.size() - 1);
        return Cursor.encode(last.lastActiveAt().toEpochMilli(), last.id());
    }

    private record Cursor(long lastActiveAt, String id) {
        static Cursor decode(String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            try {
                String raw = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
                int split = raw.indexOf(':');
                if (split <= 0) {
                    return null;
                }
                return new Cursor(Long.parseLong(raw.substring(0, split)), raw.substring(split + 1));
            } catch (RuntimeException e) {
                return null;
            }
        }

        static String encode(long lastActiveAt, String id) {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((lastActiveAt + ":" + id).getBytes(StandardCharsets.UTF_8));
        }
    }

    public record SessionRow(String id, String userId, String title, Instant createdAt,
                             Instant lastActiveAt, int messageCount) {
    }
}
