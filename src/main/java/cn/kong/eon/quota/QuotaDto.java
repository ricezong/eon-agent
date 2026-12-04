package cn.kong.eon.quota;

/** 用户额度视图：总额/已用/剩余/透支/是否耗尽。 */
public record QuotaDto(long totalQuotaTokens, long usedTokens, long remainingTokens,
                       long overdrawnTokens, boolean exhausted) {

    public static QuotaDto of(long total, long used) {
        long remaining = Math.max(0, total - used);
        long overdrawn = Math.max(0, used - total);
        return new QuotaDto(total, used, remaining, overdrawn, remaining <= 0);
    }
}