package io.lumina.framework.tx;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务提交后再执行
 *
 * <p>缓存写穿的统一入口：数据库变更提交后才把结果发布到 Redis。在事务内直接写缓存，
 * 事务回滚后缓存里就留下了从未生效的数据；等提交后再写，缓存与数据库始终一致。
 * 当前没有事务时立即执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class AfterCommitExecutor {

    private AfterCommitExecutor() {
    }

    /**
     * 注册提交后动作
     *
     * @param action 事务提交后执行的动作；无事务时立即执行
     */
    public static void execute(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
