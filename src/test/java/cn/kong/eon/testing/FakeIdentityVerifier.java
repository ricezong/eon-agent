package cn.kong.eon.testing;

import cn.kong.eon.identity.IdentityVerifier;

/**
 * 测试用身份验签：把 token 原样回显为 sub，沿用既有按用户标识隔离的测试语义；
 * 空 token 或 invalid-token 返回 null，模拟未扫码/凭证失效。
 */
public class FakeIdentityVerifier implements IdentityVerifier {

    @Override
    public String verify(String token) {
        if (token == null || token.isBlank() || "invalid-token".equals(token)) {
            return null;
        }
        return token;
    }
}