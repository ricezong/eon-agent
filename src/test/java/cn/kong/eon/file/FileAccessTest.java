package cn.kong.eon.file;

import cn.kong.eon.storage.artifact.PathWorkspace;
import cn.kong.eon.storage.db.SessionRepository;
import cn.kong.eon.testing.FakeIdentityConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeIdentityConfig.class)
class FileAccessTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private SessionRepository sessions;
    @Autowired
    private PathWorkspace workspace;

    @Test
    void fileAccessChecksOwnershipAndTraversal() throws Exception {
        String aliceId = "file-a-" + UUID.randomUUID().toString().substring(0, 8);
        String bobId = "file-b-" + UUID.randomUUID().toString().substring(0, 8);
        String sessionId = UUID.randomUUID().toString();
        sessions.create(sessionId, aliceId, "files");
        Files.writeString(workspace.downloadDir(sessionId).resolve("report.txt"), "hello file");
        Files.writeString(workspace.downloadDir(sessionId).resolve("page.html"), "<html>ok</html>");
        Files.writeString(workspace.uploadDir(sessionId).resolve("note.txt"), "user input");

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/meta?path=download/report.txt")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(10));

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/content?path=download/report.txt")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("hello file"))
                .andExpect(jsonPath("$.truncated").value(false));

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/content?path=upload/note.txt")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("user input"));

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/raw?path=download/page.html")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy",
                        org.hamcrest.Matchers.containsString("sandbox")));

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/meta?path=download/report.txt")
                        .header("Authorization", "Bearer " + bobId))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/meta?path=../state.json")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isNotFound());
    }

    @Test
    void fileListReturnsDirectChildrenAndChecksOwnership() throws Exception {
        String aliceId = "file-l-" + UUID.randomUUID().toString().substring(0, 8);
        String bobId = "file-lb-" + UUID.randomUUID().toString().substring(0, 8);
        String sessionId = UUID.randomUUID().toString();
        sessions.create(sessionId, aliceId, "files");
        Files.writeString(workspace.downloadDir(sessionId).resolve("report.txt"), "hello file");
        Files.createDirectories(workspace.downloadDir(sessionId).resolve("notes"));
        Files.writeString(workspace.downloadDir(sessionId).resolve("notes").resolve("a.md"), "# a");

        MvcResult result = mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/list")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = mapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.isArray()).isTrue();
        assertThat(body.size()).isEqualTo(2);
        assertThat(body.get(0).path("name").asText()).isEqualTo("download");
        assertThat(body.get(0).path("path").asText()).isEqualTo("download");
        assertThat(body.get(1).path("name").asText()).isEqualTo("upload");
        assertThat(body.get(1).path("path").asText()).isEqualTo("upload");

        MvcResult dl = mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/list?path=download")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode children = mapper.readTree(dl.getResponse().getContentAsString());
        assertThat(children.size()).isEqualTo(2);
        assertThat(children.get(0).path("name").asText()).isEqualTo("notes");
        assertThat(children.get(0).path("directory").asBoolean()).isTrue();
        assertThat(children.get(0).path("path").asText()).isEqualTo("download/notes");
        assertThat(children.get(1).path("name").asText()).isEqualTo("report.txt");
        assertThat(children.get(1).path("directory").asBoolean()).isFalse();
        assertThat(children.get(1).path("size").asLong()).isEqualTo(10);

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/list?path=download/notes")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("a.md"))
                .andExpect(jsonPath("$[0].path").value("download/notes/a.md"));

        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/list")
                        .header("Authorization", "Bearer " + bobId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/sessions/" + sessionId + "/files/list?path=../")
                        .header("Authorization", "Bearer " + aliceId))
                .andExpect(status().isNotFound());
    }
}
