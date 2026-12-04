package cn.kong.eon.chat;

import cn.kong.eon.chat.dto.ChatAccepted;
import cn.kong.eon.chat.dto.ChatRequest;
import cn.kong.eon.chat.upload.UploadRefDto;
import cn.kong.eon.chat.upload.UploadService;
import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 发起对话：发送前上传材料（/uploads）落盘建引用，再按引用受理（/chat JSON）；事件走独立 SSE 端点。
 */
@RestController
@RequestMapping("/api/v1")
public class ChatController {

    private final ChatService chatService;
    private final UploadService uploadService;

    public ChatController(ChatService chatService, UploadService uploadService) {
        this.chatService = chatService;
        this.uploadService = uploadService;
    }

    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ChatAccepted> chat(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
            @RequestBody ChatRequest request) {
        ChatAccepted accepted = chatService.chat(userId, request.message(), request.sessionId(), request.uploads());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
    }

    @PostMapping(value = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UploadRefDto upload(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
            @RequestParam(value = "session_id", required = false) String sessionId,
            @RequestPart("file") MultipartFile file) throws IOException {
        return uploadService.upload(userId, sessionId, file);
    }
}