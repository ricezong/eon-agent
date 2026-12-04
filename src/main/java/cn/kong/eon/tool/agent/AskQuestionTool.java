package cn.kong.eon.tool.agent;

import cn.kong.agent.engine.msg.ToolCall;
import cn.kong.agent.engine.msg.ToolResult;
import cn.kong.agent.engine.port.interaction.InteractionChannel;
import cn.kong.agent.engine.port.tool.Tool;
import cn.kong.agent.engine.port.tool.ToolContext;
import cn.kong.agent.engine.port.tool.ToolDescriptor;
import cn.kong.agent.engine.port.tool.ToolKind;
import cn.kong.eon.tool.JsonArgs;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 向用户发起结构化提问收集补充信息：阻塞等待作答，答案作为工具结果返回，不中断会话。
 */
public final class AskQuestionTool implements Tool {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "title": {"type": "string", "description": "表单标题"},
                "questions": {
                  "type": "array",
                  "minItems": 1,
                  "maxItems": 4,
                  "items": {
                    "type": "object",
                    "properties": {
                      "id": {"type": "string"},
                      "text": {"type": "string"},
                      "multiple": {"type": "boolean"},
                      "options": {
                        "type": "array",
                        "items": {
                          "type": "object",
                          "properties": {
                            "id": {"type": "string"},
                            "label": {"type": "string"}
                          },
                          "required": ["id", "label"]
                        }
                      }
                    },
                    "required": ["id", "text", "options"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["title", "questions"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper mapper;
    private final Duration interactionTimeout;

    public AskQuestionTool(ObjectMapper mapper, Duration interactionTimeout) {
        this.mapper = mapper;
        this.interactionTimeout = interactionTimeout;
    }

    @Override
    public ToolDescriptor descriptor() {
        return new ToolDescriptor("ask_question", "ask_question",
                "向用户发起提问以确认需求或收集补充信息，等待作答后继续。",
                ToolKind.OTHER, SCHEMA, false, false);
    }

    @Override
    public boolean inline() {
        return true;
    }

    @Override
    public ToolResult execute(ToolCall call, ToolContext context) {
        try {
            ObjectNode args = JsonArgs.parse(mapper, call);
            String title = JsonArgs.text(args, "title", "需要确认");
            JsonNode input = args.get("questions");
            if (input == null || !input.isArray() || input.isEmpty()) {
                return ToolResult.failure(call, "缺少 'questions' 参数");
            }
            if (input.size() > 4) {
                return ToolResult.failure(call, "一次最多提问 4 个问题");
            }
            List<InteractionChannel.Question.Ask> asks = new ArrayList<>();
            for (JsonNode item : input) {
                List<InteractionChannel.Question.Option> options = new ArrayList<>();
                JsonNode optionNodes = item.path("options");
                if (optionNodes.isArray()) {
                    for (JsonNode option : optionNodes) {
                        String id = option.path("id").asText("");
                        String label = option.path("label").asText("");
                        if (!id.isBlank() && !label.isBlank()) {
                            options.add(new InteractionChannel.Question.Option(id, label));
                        }
                    }
                }
                asks.add(new InteractionChannel.Question.Ask(
                        item.path("id").asText("q" + (asks.size() + 1)),
                        item.path("text").asText(""),
                        options,
                        item.path("multiple").asBoolean(false)));
            }
            InteractionChannel.Question question = new InteractionChannel.Question(
                    context.sessionId() + ":" + UUID.randomUUID(), title, asks);
            InteractionChannel.QuestionReply reply = context.interaction().ask(question, interactionTimeout);
            if (reply instanceof InteractionChannel.QuestionReply.Answered answered) {
                return ToolResult.success(call, render(answered.answers()));
            }
            if (reply instanceof InteractionChannel.QuestionReply.TimedOut) {
                return ToolResult.success(call, "用户未在等待时间内回答。请基于已有信息自行决策并继续，不要反复追问。");
            }
            return ToolResult.failure(call, "用户取消提问");
        } catch (IllegalArgumentException e) {
            return ToolResult.failure(call, e.getMessage());
        } catch (Exception e) {
            return ToolResult.failure(call, "提问失败: " + e.getMessage());
        }
    }

    private static String render(List<InteractionChannel.Answer> answers) {
        StringBuilder sb = new StringBuilder("用户回答：\n");
        for (InteractionChannel.Answer answer : answers) {
            sb.append("- ").append(answer.askId()).append(": ");
            if (!answer.labels().isEmpty()) {
                sb.append(String.join("、", answer.labels()));
            }
            if (answer.other() != null && !answer.other().isBlank()) {
                if (!answer.labels().isEmpty()) {
                    sb.append("；");
                }
                sb.append(answer.other());
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
