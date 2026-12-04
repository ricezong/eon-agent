package cn.kong.eon.chat;

/**
 * 破坏性操作审批裁决请求。
 */
public record ApprovalRequest(boolean allowed) {
}