package cn.kong.eon.identity;

/**
 * 身份验签端口：验签 identity token 并返回用户标识 sub；无效、过期或验签失败返回 null。
 */
public interface IdentityVerifier {

    /**
     * 验签 identity token。
     *
     * @param token 扫码确认后签发的身份 token
     * @return 验签通过的用户标识 sub，否则 null
     */
    String verify(String token);
}