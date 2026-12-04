package cn.kong.eon.testing;

import cn.kong.eon.identity.IdentityVerifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 用假验签替换远程扫码验签，测试不依赖 eon-scan 服务。
 */
@TestConfiguration
public class FakeIdentityConfig {

    @Bean
    @Primary
    public IdentityVerifier fakeIdentityVerifier() {
        return new FakeIdentityVerifier();
    }
}