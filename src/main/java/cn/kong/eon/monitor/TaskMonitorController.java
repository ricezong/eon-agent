package cn.kong.eon.monitor;

import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务监控查询：归属校验后返回会话过程数据分类投影。
 */
@RestController
@RequestMapping("/api/v1/sessions/{id}/monitor")
public class TaskMonitorController {

    private final TaskMonitorService service;

    public TaskMonitorController(TaskMonitorService service) {
        this.service = service;
    }

    @GetMapping
    public TaskMonitorDto get(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                              @PathVariable String id) {
        return service.project(userId, id);
    }
}