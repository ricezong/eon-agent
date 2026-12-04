package cn.kong.eon.config;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/** 白名单解析：空白项与重复项不参与判断，空列表即关闭后管。 */
class AdminPropertiesTest {

    @Test
    void filtersBlankAndDuplicateSubs() {
        AdminProperties properties = new AdminProperties(Arrays.asList("  a  ", "", "a", null, "b"));

        assertThat(properties.subs()).containsExactly("a", "b");
        assertThat(properties.enabled()).isTrue();
        assertThat(properties.allows("a")).isTrue();
        assertThat(properties.allows("c")).isFalse();
    }

    @Test
    void emptyConfigDisablesAdmin() {
        AdminProperties properties = new AdminProperties(Arrays.asList("", " "));

        assertThat(properties.subs()).isEmpty();
        assertThat(properties.enabled()).isFalse();
        assertThat(properties.allows("a")).isFalse();
    }
}
