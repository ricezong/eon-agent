package cn.kong.eon.quota;

import java.util.UUID;

import cn.kong.eon.quota.admin.LedgerPageDto;
import cn.kong.eon.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 额度账户核心机制集成测试（真实 SQLite）：默认建户、增量幂等、耗尽拒新、补充恢复、轻微透支。
 * 各用例独立用户标识，避免共享上下文相互干扰。
 */
@SpringBootTest
@ActiveProfiles("test")
class QuotaServiceTest {

    @Autowired
    private TokenQuotaService quota;

    private static String newUser() {
        return "quota-u-" + UUID.randomUUID();
    }

    private static String newSession() {
        return "quota-s-" + UUID.randomUUID();
    }

    @Test
    void newUserGetsDefaultQuota() {
        QuotaDto view = quota.view(newUser());
        assertEquals(2_000_000, view.totalQuotaTokens());
        assertEquals(0, view.usedTokens());
        assertEquals(2_000_000, view.remainingTokens());
        assertFalse(view.exhausted());
    }

    @Test
    void consumptionReducesRemainingAndIsIdempotent() {
        String user = newUser();
        String session = newSession();
        quota.account(user, session, null, 100, 50);
        assertEquals(150, quota.view(user).usedTokens());
        // 同检查点重复记账不重扣
        quota.account(user, session, null, 100, 50);
        assertEquals(150, quota.view(user).usedTokens());
        // 累计推进再扣增量
        quota.account(user, session, null, 200, 100);
        assertEquals(300, quota.view(user).usedTokens());
        assertEquals(1_999_700, quota.view(user).remainingTokens());
    }

    @Test
    void exhaustedRejectsNewTaskWith402() {
        String user = newUser();
        quota.account(user, newSession(), null, 2_000_000, 0);
        assertTrue(quota.view(user).exhausted());
        ApiException e = assertThrows(ApiException.class, () -> quota.assertAvailable(user));
        assertEquals(402, e.status().value());
        assertEquals("token_quota_exceeded", e.code());
    }

    @Test
    void grantRestoresAvailability() {
        String user = newUser();
        quota.account(user, newSession(), null, 2_000_000, 0);
        assertTrue(quota.view(user).exhausted());
        quota.grant(user, 1_000_000, "admin", "集成测试补充");
        QuotaDto view = quota.view(user);
        assertEquals(3_000_000, view.totalQuotaTokens());
        assertEquals(2_000_000, view.usedTokens());
        assertEquals(1_000_000, view.remainingTokens());
        assertFalse(view.exhausted());
        quota.assertAvailable(user); // 不抛
    }

    @Test
    void slightOverdraftAllowedAndShownAsZeroRemaining() {
        String user = newUser();
        quota.account(user, newSession(), null, 2_500_000, 0);
        QuotaDto view = quota.view(user);
        assertEquals(0, view.remainingTokens());
        assertEquals(500_000, view.overdrawnTokens());
        assertTrue(view.exhausted());
    }

    @Test
    void resetUsedKeepsQuotaAndRestores() {
        String user = newUser();
        quota.account(user, newSession(), null, 2_000_000, 0);
        assertTrue(quota.view(user).exhausted());
        quota.resetUsed(user, "admin", "集成测试重置");
        QuotaDto view = quota.view(user);
        assertEquals(0, view.usedTokens());
        assertEquals(2_000_000, view.remainingTokens());
        assertFalse(view.exhausted());
    }

    @Test
    void ledgerRecordsConsumptionNewestFirst() {
        String user = newUser();
        String session = newSession();
        quota.account(user, session, null, 100, 50);
        quota.account(user, session, null, 200, 100);
        LedgerPageDto page = quota.ledger(user, null, 10);
        assertEquals(2, page.items().size());
        assertEquals(150, page.items().get(0).totalTokens());
        assertEquals(150, page.items().get(1).totalTokens());
        assertNull(page.nextCursor());
    }

    @Test
    void reconcileRecomputesUsedFromLedger() {
        String user = newUser();
        String session = newSession();
        quota.account(user, session, null, 100, 50);
        quota.account(user, session, null, 300, 100);
        quota.reconcile(user);
        assertEquals(400, quota.view(user).usedTokens());
    }
}