package cn.kong.eon.chat.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * steer 请求。
 */
public record SteerRequest(@NotBlank String message) {
}
