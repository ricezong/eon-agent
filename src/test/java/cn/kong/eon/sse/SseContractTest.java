package cn.kong.eon.sse;

import cn.kong.agent.engine.event.RuntimeEvent;
import cn.kong.agent.engine.loop.TerminalReason;
import cn.kong.agent.engine.msg.LlmUsage;
import cn.kong.eon.config.EonProperties;
import cn.kong.eon.storage.artifact.PathWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SseContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final EventFormatter formatter = new EventFormatter(mapper,
            new PathWorkspace(new EonProperties(null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null)));

    @Test
    void assignsMonotonicEventIdsAndReplays() {
        SessionChannel channel = new SessionChannel("s", formatter, mapper, 100);
        channel.bind("u");
        channel.publish(formatter.format(new RuntimeEvent.RunStarted("s")));
        channel.publish(formatter.format(new RuntimeEvent.RunFinished(
                "s", TerminalReason.END_TURN, "ok", LlmUsage.ZERO, 0)));
        List<SessionChannel.Frame> captured = new ArrayList<>();
        SessionChannel.Replay replay = channel.subscribe(0, captured::add);
        assertThat(replay.frames()).hasSize(2);
        assertThat(replay.frames().get(0).eventId()).isEqualTo(1);
        assertThat(replay.frames().get(1).eventId()).isEqualTo(2);
        assertThat(replay.gap()).isFalse();
    }

    @Test
    void detectsReplayGapWhenBufferOverflowed() {
        SessionChannel channel = new SessionChannel("s", formatter, mapper, 1);
        channel.publish(formatter.format(new RuntimeEvent.RunStarted("s")));
        channel.publish(formatter.format(new RuntimeEvent.UserMessage("s", "x", List.of())));
        channel.publish(formatter.format(new RuntimeEvent.UserMessage("s", "y", List.of())));
        SessionChannel.Replay replay = channel.subscribe(1, frame -> {
        });
        assertThat(replay.gap()).isTrue();
    }

    @Test
    void replacesPreviousStreamOnResubscribe() {
        SessionChannel channel = new SessionChannel("s", formatter, mapper, 100);
        boolean[] closed = {false};
        SessionChannel.Subscriber first = new SessionChannel.Subscriber() {
            @Override
            public void onFrame(SessionChannel.Frame frame) {
            }

            @Override
            public void close() {
                closed[0] = true;
            }
        };
        channel.subscribe(0, first);
        SessionChannel.Replay replay = channel.subscribe(0, frame -> {
        });
        assertThat(closed[0]).isTrue();
        assertThat(replay.gap()).isFalse();
    }

    @Test
    void liveFramesReachSubscriber() {
        SessionChannel channel = new SessionChannel("s", formatter, mapper, 100);
        List<SessionChannel.Frame> captured = new ArrayList<>();
        channel.subscribe(0, captured::add);
        channel.publish(formatter.format(new RuntimeEvent.UserMessage("s", "你好", List.of())));
        assertThat(captured).hasSize(1);
        assertThat(captured.get(0).name()).isEqualTo("user_message");
    }
}