package com.deskpilot.server.tenant.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * C03: 部署环境初始化命令行入口。
 * 当环境变量 DESKPILOT_BOOTSTRAP_TENANT_CODE 配置时，在应用启动后幂等执行首个企业与管理员初始化。
 */
@Component
public class TenantBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TenantBootstrapRunner.class);

    private final TenantBootstrapService bootstrapService;
    private final Environment env;

    public TenantBootstrapRunner(TenantBootstrapService bootstrapService, Environment env) {
        this.bootstrapService = bootstrapService;
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) {
        String tenantCode = env.getProperty("DESKPILOT_BOOTSTRAP_TENANT_CODE");
        if (tenantCode == null || tenantCode.isBlank()) {
            return;
        }
        TenantBootstrapService.BootstrapCommand cmd = new TenantBootstrapService.BootstrapCommand(
                tenantCode,
                env.getProperty("DESKPILOT_BOOTSTRAP_TENANT_NAME", tenantCode),
                env.getProperty("DESKPILOT_BOOTSTRAP_INDUSTRY", "Enterprise"),
                env.getProperty("DESKPILOT_BOOTSTRAP_DESCRIPTION"),
                env.getProperty("DESKPILOT_BOOTSTRAP_TICKET_PREFIX"),
                env.getProperty("DESKPILOT_BOOTSTRAP_ADMIN_USERNAME", "admin"),
                env.getProperty("DESKPILOT_BOOTSTRAP_ADMIN_EMAIL", "admin@" + tenantCode + ".local"),
                env.getProperty("DESKPILOT_BOOTSTRAP_ADMIN_NAME", "系统管理员"),
                env.getProperty("DESKPILOT_BOOTSTRAP_ADMIN_PASSWORD")
        );
        TenantBootstrapService.BootstrapResult res = bootstrapService.bootstrapTenant(cmd);
        if (res.alreadyExists()) {
            log.info("Tenant bootstrap skipped (already exists): tenantCode={}, diffs={}", res.tenantCode(), res.differences());
        } else {
            log.info("Tenant bootstrap completed: tenantId={}, tenantCode={}, adminUserId={}, defaultGroupId={}",
                    res.tenantId(), res.tenantCode(), res.adminUserId(), res.defaultSkillGroupId());
        }
    }
}
