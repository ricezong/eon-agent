package cn.kong.eon.quota.admin;

import cn.kong.eon.quota.QuotaDto;
import cn.kong.eon.quota.TokenQuotaService;
import cn.kong.eon.web.AdminGuard;
import cn.kong.eon.web.ApiException;
import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运维后管接口：只提供额度查询与重置已消耗。
 * 调用方身份来自验签请求属性，{@link AdminGuard} 校验管理员白名单；操作写入既有审计表。
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private static final int MAX_REASON = 200;
    // 用户标识同时用于账本主键与目录命名，限定 URL 安全字符
    private static final Pattern USER_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final AdminGuard admin;
    private final TokenQuotaService quota;

    public AdminController(AdminGuard admin, TokenQuotaService quota) {
        this.admin = admin;
        this.quota = quota;
    }

    /** 身份确认：通过即管理员，页面据此决定是否渲染管理面板。 */
    @GetMapping("/me")
    public AdminMe me(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId) {
        admin.require(userId);
        return new AdminMe(userId);
    }

    /** 用户列表：按最近活跃倒序，query 模糊匹配用户标识。 */
    @GetMapping("/users")
    public List<AdminUserDto> users(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String caller,
                                    @RequestParam(defaultValue = "") String query,
                                    @RequestParam(defaultValue = "100") int limit) {
        admin.require(caller);
        return quota.users(query, Math.max(1, Math.min(limit, 200)));
    }

    /** 查看指定用户额度。 */
    @GetMapping("/quota/{userId}")
    public QuotaDto view(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String caller,
                         @PathVariable String userId) {
        admin.require(caller);
        requireValidUserId(userId);
        return quota.view(userId);
    }

    /** 重置指定用户的已消耗为 0，写审计后返回最新额度。 */
    @PostMapping("/quota/{userId}/reset")
    public QuotaDto reset(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String caller,
                          @PathVariable String userId,
                          @RequestBody(required = false) ResetRequest request) {
        admin.require(caller);
        requireValidUserId(userId);
        quota.resetUsed(userId, caller, normalizeReason(request == null ? null : request.reason()));
        return quota.view(userId);
    }

    private static void requireValidUserId(String userId) {
        if (userId == null || !USER_ID_PATTERN.matcher(userId).matches()) {
            throw ApiException.badRequest("invalid_user_id", "用户标识格式无效");
        }
    }

    private static String normalizeReason(String reason) {
        if (reason == null) {
            return "";
        }
        String trimmed = reason.strip();
        return trimmed.length() > MAX_REASON ? trimmed.substring(0, MAX_REASON) : trimmed;
    }

    /** 管理员身份视图。 */
    public record AdminMe(String sub) {
    }

    /** 重置请求体：原因写入审计，可空。 */
    public record ResetRequest(String reason) {
    }
}
