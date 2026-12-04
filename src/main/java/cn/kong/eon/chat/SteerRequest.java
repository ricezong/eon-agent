package cn.kong.eon.chat;

import jakarta.validation.constraints.NotBlank;

/**
 * steer 请求。
 */
public record SteerRequest(@NotBlank String message) {
}
