package cn.kong.eon.chat.upload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.eon.file.MediaTypes;
import cn.kong.eon.session.SessionGuard;
import cn.kong.eon.session.SessionService;
import cn.kong.eon.storage.artifact.PathWorkspace;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.web.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 发送前上传与按引用解析：上传确保会话（缺省即建）→摄入落盘→返回引用；
 * 受理时据 upload/ 字节真相源服务端重建内容引用（不信任客户端元数据），归属与越权统一校验。
 */
@Service
public class UploadService {

    private final SessionRepository sessions;
    private final SessionService sessionService;
    private final SessionGuard guard;
    private final AttachmentIngestService ingest;
    private final PathWorkspace workspace;

    public UploadService(SessionRepository sessions, SessionService sessionService, SessionGuard guard,
                         AttachmentIngestService ingest, PathWorkspace workspace) {
        this.sessions = sessions;
        this.sessionService = sessionService;
        this.guard = guard;
        this.ingest = ingest;
        this.workspace = workspace;
    }

    /** 发送前上传：缺省会话即建（标题取文件名），摄入落盘后返回相对路径引用。 */
    public UploadRefDto upload(String userId, String sessionId, MultipartFile file) throws IOException {
        SessionRepository.SessionRow row;
        if (sessionId == null || sessionId.isBlank()) {
            String name = file.getOriginalFilename();
            row = sessionService.create(userId, name == null || name.isBlank() ? "附件" : name);
        } else {
            row = sessions.find(userId, sessionId)
                    .orElseThrow(() -> ApiException.notFound("session_not_found", "会话不存在"));
        }
        AttachmentIngestService.Ingested ingested = ingest.ingestUpload(
                row.id(), file.getOriginalFilename(), file.getBytes(), file.getContentType());
        ContentRef ref = ingested.content().get(0);
        String rel = workspace.relativize(row.id(), Path.of(ref.path()));
        return new UploadRefDto(row.id(), rel, ref.kind().name().toLowerCase(Locale.ROOT),
                ref.mediaType(), ref.sizeBytes(), ref.displayName());
    }

    /** 按相对路径重建内容引用：限 upload/、归属校验、越权防护，类型/大小/展示名据文件重导。 */
    public List<ContentRef> resolveRefs(String userId, String sessionId, List<String> paths) {
        guard.require(userId, sessionId);
        List<ContentRef> out = new ArrayList<>();
        for (String path : paths) {
            if (path == null || !path.startsWith("upload/")) {
                throw ApiException.badRequest("bad_request", "引用须为 upload/ 路径");
            }
            Path file;
            try {
                file = workspace.resolve(sessionId, path);
            } catch (IllegalArgumentException e) {
                throw ApiException.notFound("file_not_found", "上传文件不存在");
            }
            String mime = MediaTypes.probe(file);
            ContentKind kind = ContentKinds.of(mime);
            long size;
            try {
                size = Files.size(file);
            } catch (IOException e) {
                size = 0;
            }
            String name = UploadNames.displayName(file.getFileName().toString());
            out.add(new ContentRef(kind, file.toString(), mime, size, name));
        }
        return out;
    }
}