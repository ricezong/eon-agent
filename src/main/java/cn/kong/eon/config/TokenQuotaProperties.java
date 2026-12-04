package cn.kong.eon.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 用户 Token 额度账户配置（独立绑定，避免改动 EonProperties 记录元数）。
 * 额度永久有效；默认额度只是建议值，最终由项目所有者确定。
 *
 * @param enabled         是否启用用户额度账户
 * @param defaultTokens   新用户初始额度
 * @param exhaustedStatus 额度不足返回的 HTTP 状态（建议 402）
 */
@ConfigurationProperties(prefix = "eon.token-quota")
public record TokenQuotaProperties(Boolean enabled, Long defaultTokens, Integer exhaustedStatus) {

    public TokenQuotaProperties {
        enabled = enabled == null || enabled;
        defaultTokens = defaultTokens == null || defaultTokens <= 0 ? 2_000_000L : defaultTokens;
        exhaustedStatus = exhaustedStatus == null || exhaustedStatus <= 0 ? 402 : exhaustedStatus;
    }
}