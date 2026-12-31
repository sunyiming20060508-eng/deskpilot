package com.deskpilot.server.common.tx;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 将外部副作用（WebSocket 实时推送、Redis ZSet 同步等）延迟到数据库事务成功提交后执行。
 * 提交后的非致命副作用失败单独记录日志与指标，避免已提交的业务返回 500 诱导客户端重复创建。
 */
@Component
public class AfterCommitExecutor {

    private static final Logger log = LoggerFactory.getLogger(AfterCommitExecutor.class);
    private final Counter afterCommitFailureCounter;

    @Autowired
    public AfterCommitExecutor(MeterRegistry meterRegistry) {
        this.afterCommitFailureCounter = Counter.builder("deskpilot_after_commit_failure_total")
                .description("Post-commit side-effect failures (Redis/WebSocket) isolated from committed DB tx")
                .register(meterRegistry);
    }

    public AfterCommitExecutor() {
        this.afterCommitFailureCounter = null;
    }

    public void run(Runnable action) {
        if (action == null) {
            return;
        }
        Runnable safeAction = () -> {
            try {
                action.run();
            } catch (Exception ex) {
                if (afterCommitFailureCounter != null) {
                    afterCommitFailureCounter.increment();
                }
                log.warn("Post-commit side effect failed (DB transaction already committed): {}", ex.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safeAction.run();
                }
            });
        } else {
            safeAction.run();
        }
    }
}
