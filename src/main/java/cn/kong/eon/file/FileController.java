package cn.kong.eon.file;

import cn.kong.eon.web.UserIdentityFilter;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 会话文件接口：归属校验后从 download/ 只读访问。
 */
@RestController
@RequestMapping("/api/v1/sessions/{id}/files")
public class FileController {

    private final FileService fileService;

    public FileController(FileService fileService) {
        this.fileService = fileService;
    }

    @GetMapping("/list")
    public List<FileEntryDto> list(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                   @PathVariable String id,
                                   @RequestParam(defaultValue = "") String path) {
        return fileService.list(userId, id, path);
    }

    @GetMapping("/meta")
    public FileMetaDto meta(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                            @PathVariable String id,
                            @RequestParam String path) {
        return fileService.meta(userId, id, path);
    }

    @GetMapping("/content")
    public FileContentDto content(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                  @PathVariable String id,
                                  @RequestParam String path) {
        return fileService.content(userId, id, path);
    }

    @GetMapping("/raw")
    public ResponseEntity<Resource> raw(@RequestAttribute(UserIdentityFilter.USER_ID_ATTRIBUTE) String userId,
                                        @PathVariable String id,
                                        @RequestParam String path) {
        FileService.RawFile file = fileService.rawWithMeta(userId, id, path);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, file.contentType())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_LENGTH, Long.toString(file.size()));
        if (file.contentType().contains("html") || file.contentType().contains("svg")) {
            builder.header("Content-Security-Policy",
                    "sandbox; default-src 'none'; img-src data:; style-src 'unsafe-inline'");
        }
        return builder.body(file.resource());
    }
}
