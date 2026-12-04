package cn.kong.eon.storage.db;

import cn.kong.eon.config.EonProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 数据库与 JDBC 装配；数据库初始化在 SqliteDatabase 构造期完成。
 */
@Configuration
public class DatabaseConfig {

    @Bean
    public SqliteDatabase sqliteDatabase(EonProperties properties) {
        return new SqliteDatabase(properties);
    }

    @Bean
    public JdbcTemplate jdbcTemplate(SqliteDatabase database) {
        return database.jdbc();
    }
}
