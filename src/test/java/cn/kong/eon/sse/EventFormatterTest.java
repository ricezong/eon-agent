package cn.kong.eon.sse;

import cn.kong.agent.engine.compaction.CompactionTrigger;
import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.agent.engine.loop.TerminalReason;
import cn.kong.agent.engine.msg.ContentRef;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.todo.Todo;
import cn.kong.agent.engine.todo.TodoStatus;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EventFormatterTest {

    @TempDir
    static Path temp;

    private final EventFormatter formatter = new EventFormatter(new ObjectMapper(),
            new PathWorkspace(new EonProperties(null, null, null, null, null, null, null,
                    null, new EonProperties.Storage(temp.resolve("ws").toString(), null, null, true),
                    null, null, null, null, null)));

    @Test
    void formatsUserMessageContentRelativized() {
        EventFormatter.WireEvent wire = formatter.format(new RuntimeEvent.UserMessage(
                "s", "看图", List.of(ContentRef.image("/tmp/x/pic.png", "image/png"))));
        assertThat(data(wire)).containsEntry("text", "看图");
        List<?> content = (List<?>) data(wire).get("content");
        assertThat(content).hasSize(1);
        Map<?, ?> row = (Map<?, ?>) content.get(0);
        assertThat(row.get("kind")).isEqualTo("image");
        assertThat(row.get("path")).isEqualTo("pic.png");
        assertThat(row.get("media_type")).isEqualTo("image/png");
    }

    @Test
    void omitsContentWhenEmpty() {
        EventFormatter.WireEvent wire = formatter.format(new RuntimeEvent.UserMessage("s", "hi", List.of()));
        assertThat(data(wire)).doesNotContainKey("content");
    }

    @Test
    void formatsModelDeltaWithEnvelope() {
        EventFormatter.WireEvent wire = formatter.format(new RuntimeEvent.ContentBlockDelta(
                "s", 2, 1, RuntimeEvent.ContentBlockDelta.Kind.TEXT_DELTA, null, "你好"));
        assertThat(wire.type()).isEqualTo("content_block_delta");
        assertThat(wire.body()).containsEntry("v", 1)
                .containsEntry("session_id", "s").containsEntry("turn", 2);
        assertThat(wire.closeStream()).isFalse();
        assertThat(data(wire)).containsEntry("block_index", 1)
                .containsEntry("kind", "text_delta").containsEntry("delta", "你好");
    }

    @Test
    void formatsRunFinishedWithoutClosingStream() {
        EventFormatter.WireEvent wire = formatter.format(new RuntimeEvent.RunFinished(
                "s", TerminalReason.END_TURN, "完成", new LlmUsage(10, 5), 0));
        assertThat(wire.type()).isEqualTo("run_finished");
        assertThat(wire.closeStream()).isFalse();
        assertThat(data(wire)).containsEntry("reason", "end_turn");
    }

    @Test
    void formatsDeniedToolFinished() {
        ToolCall call = new ToolCall("c1", "write_file", "{}");
        EventFormatter.WireEvent wire = formatter.format(
                new RuntimeEvent.ToolExecutionFinished("s", ToolResult.denied(call, "拒绝")));
        assertThat(wire.type()).isEqualTo("tool_finished");
        assertThat(data(wire)).containsEntry("status", "denied");
    }

    @Test
    void formatsCompactionApplied() {
        EventFormatter.WireEvent wire = formatter.format(
                new RuntimeEvent.CompactionApplied("s", CompactionTrigger.AUTO, 1000, 400));
        assertThat(wire.type()).isEqualTo("context_compacted");
        assertThat(data(wire)).containsEntry("trigger", "auto")
                .containsEntry("before_tokens", 1000L).containsEntry("after_tokens", 400L);
    }

    @Test
    void formatsTodosUpdated() {
        EventFormatter.WireEvent wire = formatter.format(new RuntimeEvent.TodosUpdated("s",
                List.of(new Todo("t1", "步骤", TodoStatus.PENDING))));
        assertThat(wire.type()).isEqualTo("todos_updated");
        assertThat((List<?>) data(wire).get("todos")).hasSize(1);
    }

    @Test
    void formatsToolPreparing() {
        EventFormatter.WireEvent wire = formatter.format(
                new RuntimeEvent.ToolPreparing("s", 2, "c1", "web_search"));
        assertThat(wire.type()).isEqualTo("tool_preparing");
        assertThat(data(wire)).containsEntry("tool_call_id", "c1").containsEntry("name", "web_search");
    }

    @Test
    void streamResetClosesStream() {
        EventFormatter.WireEvent wire = formatter.streamReset("s", "event_gap");
        assertThat(wire.type()).isEqualTo("stream_reset");
        assertThat(wire.closeStream()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(EventFormatter.WireEvent wire) {
        return (Map<String, Object>) wire.body().get("data");
    }
}