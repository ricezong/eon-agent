package cn.kong.eon.quota;

import cn.kong.eon.quota.admin.LedgerPageDto;
import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户额度查询：当前总额/已用/剩余/透支/耗尽。身份只来自验签请求属性。
 */
@RestController
@RequestMapping("/api/v1/token-quota")
public class TokenQuotaController {

    private final TokenQuotaService quota;

    public TokenQuotaController(TokenQuotaService quota) {
        this.quota = quota;
    }

    @GetMapping
    public QuotaDto get(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId) {
        return quota.view(userId);
    }

    @GetMapping("/ledger")
    public LedgerPageDto ledger(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                @org.springframework.web.bind.annotation.RequestParam(required = false) Long cursor,
                                @org.springframework.web.bind.annotation.RequestParam(defaultValue = "20") int limit) {
        return quota.ledger(userId, cursor, limit);
    }
}