package cn.kong.eon.memory;

import cn.kong.eon.memory.MemoryStore;
import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 当前用户记忆的只读列表与删除。
 */
@RestController
@RequestMapping("/api/v1/memories")
public class MemoryController {

    private final MemoryStore memories;

    public MemoryController(MemoryStore memories) {
        this.memories = memories;
    }

    @GetMapping
    public List<MemoryStore.Memory> list(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId) {
        return memories.list(userId);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                       @PathVariable String id) {
        if (!memories.delete(userId, id)) {
            throw cn.kong.eon.web.ApiException.notFound("memory_not_found", "记忆不存在");
        }
    }
}
