package cn.kong.eon.storage.db;

import cn.kong.eon.config.EonProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * SQLite 连接与建表引导：缺表即建，不做版本防护（个人维护，无需兼容存量库）。
 */
public final class SqliteDatabase {

    private static final Logger log = LoggerFactory.getLogger(SqliteDatabase.class);

    private final Path dbPath;
    private final JdbcTemplate jdbc;

    public SqliteDatabase(EonProperties properties) {
        this.dbPath = Path.of(properties.storage().dbPath()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(dbPath.getParent());
        } catch (IOException e) {
            throw new IllegalStateException("无法创建数据库目录: " + dbPath.getParent(), e);
        }

        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setBusyTimeout(5_000);
        config.enforceForeignKeys(true);

        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dbPath);
        this.jdbc = new JdbcTemplate(dataSource);
        initialize();
    }

    private void initialize() {
        jdbc.execute("DROP TABLE IF EXISTS schema_version");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS chat_sessions (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_active_at INTEGER NOT NULL,
                    message_count INTEGER NOT NULL DEFAULT 0
                )
                """);
        jdbc.execute("""
                CREATE INDEX IF NOT EXISTS idx_chat_sessions_user_active
                ON chat_sessions(user_id, last_active_at DESC, id DESC)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS user_token_accounts (
                    user_id TEXT PRIMARY KEY,
                    total_quota_tokens INTEGER NOT NULL,
                    used_tokens INTEGER NOT NULL DEFAULT 0,
                    version INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS token_usage_ledger (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id TEXT NOT NULL,
                    session_id TEXT NOT NULL,
                    run_id TEXT,
                    checkpoint INTEGER NOT NULL,
                    input_tokens INTEGER NOT NULL,
                    output_tokens INTEGER NOT NULL,
                    total_tokens INTEGER NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE UNIQUE INDEX IF NOT EXISTS idx_ledger_session_checkpoint
                ON token_usage_ledger(session_id, checkpoint)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS session_token_checkpoints (
                    session_id TEXT PRIMARY KEY,
                    last_accounted_input INTEGER NOT NULL DEFAULT 0,
                    last_accounted_output INTEGER NOT NULL DEFAULT 0,
                    updated_at INTEGER NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS token_quota_admin_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id TEXT NOT NULL,
                    operator TEXT NOT NULL,
                    action TEXT NOT NULL,
                    amount_tokens INTEGER NOT NULL,
                    before_quota INTEGER NOT NULL,
                    after_quota INTEGER NOT NULL,
                    reason TEXT,
                    created_at INTEGER NOT NULL
                )
                """);

        log.info("SQLite 已就绪: path={}", dbPath);
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public boolean ping() {
        try (Connection connection = jdbc.getDataSource().getConnection()) {
            return connection.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }
}
