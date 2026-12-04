package cn.kong.eon.quota;

/** 后管用户列表项：额度总量与使用情况。 */
public record AdminUserDto(String userId, long totalQuotaTokens, long usedTokens,
                           long remainingTokens, boolean exhausted) {

    static AdminUserDto of(TokenQuotaRepository.AccountRow row) {
        long remaining = Math.max(0, row.totalQuotaTokens() - row.usedTokens());
        return new AdminUserDto(row.userId(), row.totalQuotaTokens(), row.usedTokens(),
                remaining, remaining <= 0);
    }
}
