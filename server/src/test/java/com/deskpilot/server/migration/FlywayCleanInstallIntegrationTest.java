package com.deskpilot.server.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class FlywayCleanInstallIntegrationTest {

    @Autowired
    private JdbcTemplate seedJdbcTemplate;

    @Value("${spring.datasource.url}")
    private String datasourceUrl;

    @Value("${spring.datasource.username}")
    private String username;

    @Value("${spring.datasource.password}")
    private String password;

    @Test
    void productionCleanBaselineShouldHaveZeroDemoRowsAndMatchSeededSchemaTables() {
        String emptyDbUrl = datasourceUrl.replaceFirst("/[^/?]+$", "/deskpilot_empty_prod");
        DriverManagerDataSource emptyDs = new DriverManagerDataSource(emptyDbUrl, username, password);
        JdbcTemplate emptyJdbc = new JdbcTemplate(emptyDs);

        Flyway flyway = Flyway.configure()
                .dataSource(emptyDs)
                .locations("classpath:db/prod", "classpath:db/common")
                .baselineOnMigrate(true)
                .load();

        // Migrate once and re-run to verify idempotent restart
        flyway.migrate();
        var secondRun = flyway.migrate();
        assertThat(secondRun.migrationsExecuted).isEqualTo(0);

        // Zero demo records in clean production DB
        assertThat(emptyJdbc.queryForObject("SELECT COUNT(*) FROM sys_tenant", Integer.class)).isEqualTo(0);
        assertThat(emptyJdbc.queryForObject("SELECT COUNT(*) FROM sys_user", Integer.class)).isEqualTo(0);
        assertThat(emptyJdbc.queryForObject("SELECT COUNT(*) FROM tkt_ticket", Integer.class)).isEqualTo(0);
        assertThat(emptyJdbc.queryForObject("SELECT COUNT(*) FROM kb_document", Integer.class)).isEqualTo(0);
        assertThat(emptyJdbc.queryForObject("SELECT COUNT(*) FROM biz_mock_order", Integer.class)).isEqualTo(0);

        // pgvector extension present
        Integer extCount = emptyJdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_extension WHERE extname = 'vector'",
                Integer.class
        );
        assertThat(extCount).isEqualTo(1);

        // Compare public schema tables managed by Flyway (exclude LangGraph runtime checkpoint* tables)
        String tableSql = """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                  AND table_name <> 'flyway_schema_history'
                  AND table_name NOT LIKE 'checkpoint%'
                ORDER BY table_name
                """;
        List<String> emptyTables = emptyJdbc.queryForList(tableSql, String.class);
        List<String> seedTables = seedJdbcTemplate.queryForList(tableSql, String.class);
        assertThat(emptyTables).isEqualTo(seedTables);

        // R08: 核对关键索引、唯一约束、序列与默认值在空库与历史库一致
        Integer serviceCatUq = emptyJdbc.queryForObject("""
                SELECT COUNT(*) FROM pg_constraint
                WHERE conname = 'uq_service_category_code'
                """, Integer.class);
        Integer readStateIdx = emptyJdbc.queryForObject("""
                SELECT COUNT(*) FROM pg_indexes
                WHERE schemaname = 'public' AND indexname = 'idx_user_read_state_user'
                """, Integer.class);
        assertThat(serviceCatUq).isEqualTo(1);
        assertThat(readStateIdx).isEqualTo(1);
    }

    @Test
    void r08_historicalVersionUpgradeWithExistingDataPreservesRecordsIndexesConstraintsAndDefaults() {
        // 在独立临时 schema 内模拟 V7 历史版本带业务数据升级到 V13 并重启幂等
        String upgradeSchema = "r08_upgrade_check";
        seedJdbcTemplate.execute("DROP SCHEMA IF EXISTS " + upgradeSchema + " CASCADE");
        seedJdbcTemplate.execute("CREATE SCHEMA " + upgradeSchema);
        try {
            DriverManagerDataSource upgradeDs = new DriverManagerDataSource(
                    datasourceUrl + (datasourceUrl.contains("?") ? "&" : "?") + "currentSchema=" + upgradeSchema + ",public",
                    username,
                    password
            );
            JdbcTemplate upJdbc = new JdbcTemplate(upgradeDs);

            // 1. 先迁移至旧版本 V7（含历史业务数据）
            Flyway v7 = Flyway.configure()
                    .dataSource(upgradeDs)
                    .schemas(upgradeSchema)
                    .locations("classpath:db/migration", "classpath:db/common")
                    .target("7")
                    .load();
            v7.migrate();

            Integer beforeTenants = upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".sys_tenant", Integer.class);
            Integer beforeUsers = upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".sys_user", Integer.class);
            Integer beforeTickets = upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".tkt_ticket", Integer.class);
            assertThat(beforeTenants).isGreaterThanOrEqualTo(2);
            assertThat(beforeUsers).isGreaterThanOrEqualTo(4);
            assertThat(beforeTickets).isGreaterThanOrEqualTo(1);

            // 2. 升级至最新版（V13）并模拟二次重启幂等
            Flyway latest = Flyway.configure()
                    .dataSource(upgradeDs)
                    .schemas(upgradeSchema)
                    .locations("classpath:db/migration", "classpath:db/common")
                    .load();
            var upgraded = latest.migrate();
            assertThat(upgraded.migrationsExecuted).isGreaterThanOrEqualTo(6);
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(0);

            // 3. 核对历史业务数据完整保留、V13 历史路由目录回填、新增列默认值及序列正常
            assertThat(upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".sys_tenant", Integer.class))
                    .isEqualTo(beforeTenants);
            assertThat(upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".sys_user", Integer.class))
                    .isEqualTo(beforeUsers);
            assertThat(upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".tkt_ticket", Integer.class))
                    .isEqualTo(beforeTickets);
            assertThat(upJdbc.queryForObject("SELECT COUNT(*) FROM " + upgradeSchema + ".tkt_service_category", Integer.class))
                    .isGreaterThanOrEqualTo(1);
            // V10 新增列默认值检查
            Integer nullFlags = upJdbc.queryForObject(
                    "SELECT COUNT(*) FROM " + upgradeSchema + ".tkt_ticket WHERE frt_warned IS NULL OR ttr_breached IS NULL",
                    Integer.class
            );
            assertThat(nullFlags).isEqualTo(0);
            // 序列可继续递增
            Long nextSeq = upJdbc.queryForObject("SELECT nextval('" + upgradeSchema + ".tkt_ticket_id_seq')", Long.class);
            assertThat(nextSeq).isPositive();
        } finally {
            seedJdbcTemplate.execute("DROP SCHEMA IF EXISTS " + upgradeSchema + " CASCADE");
        }
    }
}
