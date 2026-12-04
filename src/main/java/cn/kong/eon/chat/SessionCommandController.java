package cn.kong.eon.chat;

import cn.kong.eon.chat.dto.AnswerRequest;
import cn.kong.eon.chat.dto.ApprovalRequest;
import cn.kong.eon.chat.dto.SteerAckDto;
import cn.kong.eon.chat.dto.SteerRequest;
import cn.kong.eon.web.UserIdentityFilter;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运行期控制：中断、steer 与提问作答。
 */
@RestController
@RequestMapping("/api/v1/sessions/{id}")
public class SessionCommandController {

    private final ChatService chatService;

    public SessionCommandController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping("/interrupt")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void interrupt(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                          @PathVariable String id) {
        chatService.interrupt(userId, id);
    }

    @PostMapping("/steer")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SteerAckDto steer(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                             @PathVariable String id,
                             @Valid @RequestBody SteerRequest request) {
        return chatService.steer(userId, id, request);
    }

    @PostMapping("/answer")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void answer(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                       @PathVariable String id,
                       @Valid @RequestBody AnswerRequest request) {
        chatService.answer(userId, id, request);
    }

    @PostMapping("/approvals/{callId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void approve(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                        @PathVariable String id,
                        @PathVariable String callId,
                        @RequestBody ApprovalRequest request) {
        chatService.approve(userId, id, callId, request.allowed());
    }
}
