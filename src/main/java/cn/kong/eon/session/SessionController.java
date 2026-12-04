package cn.kong.eon.session;

import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话索引接口；身份只来自 UserIdentityFilter 设置的请求属性。
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @GetMapping
    public SessionPageDto list(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                               @RequestParam(defaultValue = "20") int limit,
                               @RequestParam(required = false) String cursor) {
        return sessionService.list(userId, limit, cursor);
    }

    @GetMapping("/{id}")
    public SessionDetailDto get(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                @PathVariable String id,
                                @RequestParam(name = "before_seq", required = false) Long beforeSeq,
                                @RequestParam(defaultValue = "100") int limit) {
        return sessionService.get(userId, id, beforeSeq, limit);
    }

    @GetMapping("/{id}/context")
    public ContextUsageDto context(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                   @PathVariable String id) {
        return sessionService.contextUsage(userId, id);
    }

    @PostMapping("/{id}/compact")
    public CompactResponse compact(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                   @PathVariable String id) {
        return sessionService.compact(userId, id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void delete(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                       @PathVariable String id) {
        sessionService.delete(userId, id);
    }
}
