package cn.kong.eon.tool.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UrlPolicyTest {

    @Test
    void rejectsNonHttpAndCredentials() {
        assertThatThrownBy(() -> UrlPolicy.validate("ftp://example.com/file"))
                .hasMessageContaining("http/https");
        assertThatThrownBy(() -> UrlPolicy.validate("http://user:pass@example.com/"))
                .hasMessageContaining("userinfo");
    }

    @Test
    void rejectsLoopbackPrivateAndNonStandardPorts() {
        assertThatThrownBy(() -> UrlPolicy.validate("http://127.0.0.1/"))
                .hasMessageContaining("受限");
        assertThatThrownBy(() -> UrlPolicy.validate("http://localhost/"))
                .hasMessageContaining("受限");
        assertThatThrownBy(() -> UrlPolicy.validate("http://[::1]/"))
                .hasMessageContaining("受限");
        assertThatThrownBy(() -> UrlPolicy.validate("http://10.0.0.1/"))
                .hasMessageContaining("受限");
        assertThatThrownBy(() -> UrlPolicy.validate("http://example.com:8080/"))
                .hasMessageContaining("端口");
    }

    @Test
    void rejectsMalformedUrl() {
        assertThatThrownBy(() -> UrlPolicy.validate("not a url"))
                .hasMessageContaining("格式");
    }
}
