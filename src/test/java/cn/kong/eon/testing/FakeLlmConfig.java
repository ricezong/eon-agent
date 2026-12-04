package cn.kong.eon.testing;

import cn.kong.agent.engine.port.model.LlmPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 用假模型替换真实模型适配器。
 */
@TestConfiguration
public class FakeLlmConfig {

    @Bean
    @Primary
    public LlmPort fakeLlmPort() {
        return new FakeLlmPort();
    }
}
