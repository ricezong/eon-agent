package cn.kong.eon.runtime;

import cn.kong.agent.engine.msg.ContentKind;
import cn.kong.agent.engine.msg.ContentRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 用户消息组装契约：附件清单带工作区相对路径，只发附件时消息不为空。 */
class OpenAiLlmClientTest {

    @Test
    void keepsPlainTextWithoutAttachments() {
        assertThat(OpenAiLlmClient.userText("你好", List.of())).isEqualTo("你好");
    }

    @Test
    void appendsManifestAfterText() {
        ContentRef ref = new ContentRef(ContentKind.FILE, "D:/ws/s1/upload/9f2c-data.zip",
                "application/zip", 1536, "data.zip");

        String text = OpenAiLlmClient.userText("解压这个", List.of(ref));

        assertThat(text).isEqualTo("解压这个\n\n[附件] upload/9f2c-data.zip（文件，1.5 KB）");
    }

    @Test
    void manifestSurvivesEmptyText() {
        ContentRef ref = new ContentRef(ContentKind.AUDIO, "D:/ws/s1/upload/3a71-song.mp3",
                "audio/mpeg", 2_500_000, "song.mp3");

        String text = OpenAiLlmClient.userText("", List.of(ref));

        assertThat(text).isEqualTo("[附件] upload/3a71-song.mp3（音频，2.4 MB）");
    }

    @Test
    void listsEveryAttachmentOnItsOwnLine() {
        List<ContentRef> refs = List.of(
                new ContentRef(ContentKind.IMAGE, "D:/ws/s1/upload/a.png", "image/png", 10, "a.png"),
                new ContentRef(ContentKind.DOCUMENT, "D:/ws/s1/upload/b.md", "text/markdown", 2048, "b.md"));

        assertThat(OpenAiLlmClient.attachmentManifest(refs))
                .isEqualTo("[附件] upload/a.png（图片，10 字节）\n[附件] upload/b.md（文档，2.0 KB）");
    }

    @Test
    void resolvesWorkspacePrefixFromAbsolutePath() {
        assertThat(OpenAiLlmClient.referencePath("C:\\ws\\s1\\upload\\x.txt")).isEqualTo("upload/x.txt");
        assertThat(OpenAiLlmClient.referencePath("/data/s1/download/reports/r.md"))
                .isEqualTo("download/reports/r.md");
        assertThat(OpenAiLlmClient.referencePath("upload/plain.txt")).isEqualTo("upload/plain.txt");
        assertThat(OpenAiLlmClient.referencePath("/tmp/loose.txt")).isEqualTo("loose.txt");
    }
}
