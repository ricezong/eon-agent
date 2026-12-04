package cn.kong.eon.quota.admin;

import cn.kong.eon.quota.TokenQuotaService;
import cn.kong.eon.testing.FakeIdentityConfig;
import cn.kong.eon.testing.FakeLlmConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 后管契约：白名单外一律 403，管理员可查询并重置已消耗，操作写审计。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({FakeLlmConfig.class, FakeIdentityConfig.class})
@TestPropertySource(properties = "eon.admin.subs[0]=admin-user")
class AdminControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TokenQuotaService quota;

    @Test
    void missingTokenIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminIsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/me").header("Authorization", "Bearer member-1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("admin_required"));

        mockMvc.perform(get("/api/v1/admin/quota/target-1").header("Authorization", "Bearer member-1"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminResetsUsedTokensAndWritesAudit() throws Exception {
        String userId = "target-" + UUID.randomUUID().toString().substring(0, 8);
        quota.ensureAccount(userId);
        quota.account(userId, "s-" + UUID.randomUUID(), "r1", 120, 30);
        assertThat(quota.view(userId).usedTokens()).isEqualTo(150);

        mockMvc.perform(post("/api/v1/admin/quota/" + userId + "/reset")
                        .header("Authorization", "Bearer admin-user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"测试重置\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.used_tokens").value(0))
                .andExpect(jsonPath("$.remaining_tokens").value(2_000_000));

        assertThat(quota.view(userId).usedTokens()).isZero();
        assertThat(quota.auditLogs(userId, 5)).hasSize(1);
    }

    @Test
    void adminListsAndSearchesUsers() throws Exception {
        String alpha = "alpha-" + UUID.randomUUID().toString().substring(0, 8);
        String beta = "beta-" + UUID.randomUUID().toString().substring(0, 8);
        quota.ensureAccount(alpha);
        quota.ensureAccount(beta);
        quota.account(alpha, "s-" + UUID.randomUUID(), "r1", 10, 5);

        mockMvc.perform(get("/api/v1/admin/users")
                        .param("query", alpha)
                        .header("Authorization", "Bearer admin-user"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].user_id").value(alpha))
                .andExpect(jsonPath("$[0].used_tokens").value(15));

        mockMvc.perform(get("/api/v1/admin/users")
                        .param("query", beta)
                        .header("Authorization", "Bearer admin-user"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].user_id").value(beta));
    }

    @Test
    void invalidUserIdIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/quota/bad..id").header("Authorization", "Bearer admin-user"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_user_id"));
    }
}
