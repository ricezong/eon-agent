package cn.kong.eon.web;

import cn.kong.eon.config.AdminProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 管理员校验：身份由 {@link UserIdentityFilter} 验签得到，这里只判断 sub 是否在白名单内。
 * 白名单为空视为后管未启用，同样拒绝。
 */
@Component
public class AdminGuard {

    private final AdminProperties properties;

    public AdminGuard(AdminProperties properties) {
        this.properties = properties;
    }

    /** 非管理员或后管未启用时抛 403。 */
    public void require(String userId) {
        if (!properties.enabled() || !properties.allows(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "admin_required", "需要管理员权限");
        }
    }
}
