package cn.kong.eon.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 运维后管配置：管理员 sub 白名单。为空时后管关闭，所有管理接口一律拒绝。
 */
@ConfigurationProperties(prefix = "eon.admin")
public record AdminProperties(List<String> subs) {

    public AdminProperties {
        subs = subs == null ? List.of()
                : subs.stream()
                        .filter(sub -> sub != null && !sub.isBlank())
                        .map(String::strip)
                        .distinct()
                        .toList();
    }

    /** 是否启用后管（配置了至少一个管理员）。 */
    public boolean enabled() {
        return !subs.isEmpty();
    }

    /** 该用户是否在管理员白名单内。 */
    public boolean allows(String userId) {
        return userId != null && subs.contains(userId);
    }
}
