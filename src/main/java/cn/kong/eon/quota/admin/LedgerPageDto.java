package cn.kong.eon.quota.admin;

import java.util.List;

import cn.kong.eon.quota.TokenQuotaRepository.LedgerRow;

/** 消费流水分页：items 按 id 倒序，nextCursor 为更早一页上界（不含），null 表示已到最早。 */
public record LedgerPageDto(List<LedgerRow> items, Long nextCursor) {
}