package cn.kong.eon.quota.admin;

import cn.kong.eon.config.TokenQuotaProperties;
import cn.kong.eon.quota.TokenQuotaRepository;
import cn.kong.eon.quota.TokenQuotaService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;

/**
 * 受控管理员 CLI（本地运维，不开放 HTTP，不复用用户凭证）：发放/重置/查询用户额度，全部写审计。
 * 复用额度仓储与服务，不重复 SQL；操作人由参数传入用于审计。数据库须已由应用初始化为 v4。
 *
 * <p>用法：{@code QuotaAdminCli <dbPath> grant <userId> <tokens> <operator> [reason]}
 * ／{@code reset <userId> <operator> [reason]}／{@code view <userId>}。
 */
public final class QuotaAdminCli {

    private QuotaAdminCli() {
    }

    public static void main(String[] args) {
        if (args.length < 3) {
            usage();
            System.exit(1);
            return;
        }
        String dbPath = args[0];
        String action = args[1];
        String userId = args[2];
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + dbPath);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TokenQuotaProperties properties = new TokenQuotaProperties(true, 2_000_000L, 402);
        TokenQuotaService quota = new TokenQuotaService(new TokenQuotaRepository(jdbc, properties), properties);
        switch (action) {
            case "grant" -> {
                if (args.length < 5) {
                    usage();
                    System.exit(1);
                    return;
                }
                long tokens = Long.parseLong(args[3]);
                String reason = args.length > 5 ? args[5] : "";
                quota.grant(userId, tokens, args[4], reason);
                System.out.println("已发放 " + tokens + " 词元给 " + userId);
            }
            case "reset" -> {
                if (args.length < 4) {
                    usage();
                    System.exit(1);
                    return;
                }
                String reason = args.length > 4 ? args[4] : "";
                quota.resetUsed(userId, args[3], reason);
                System.out.println("已重置 " + userId + " 的已消耗");
            }
            case "view" -> System.out.println(quota.view(userId));
            case "reconcile" -> {
                quota.reconcile(userId);
                System.out.println("已对账 " + userId + "：" + quota.view(userId));
            }
            case "audit" -> {
                int limit = args.length > 3 ? Integer.parseInt(args[3]) : 20;
                quota.auditLogs(userId, limit).forEach(System.out::println);
            }
            default -> {
                usage();
                System.exit(1);
            }
        }
    }

    private static void usage() {
        System.err.println("用法: QuotaAdminCli <dbPath> <grant|reset|view|reconcile|audit> <userId> [tokens] [operator] [reason]");
    }
}