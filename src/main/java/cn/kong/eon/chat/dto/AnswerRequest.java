package cn.kong.eon.chat.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 回答提问请求；必须带 question_id，答案按 ask_id 对齐。
 */
public record AnswerRequest(
        @NotBlank String questionId,
        @NotEmpty List<@Valid AnswerItem> answers) {

    public record AnswerItem(@NotBlank String askId, List<String> labels, String other) {
        public AnswerItem {
            labels = labels == null ? List.of() : List.copyOf(labels);
        }
    }
}
