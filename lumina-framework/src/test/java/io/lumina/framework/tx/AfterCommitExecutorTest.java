package io.lumina.framework.tx;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AfterCommitExecutor 单元测试
 *
 * <p>用 {@link TransactionSynchronizationManager} 的手工同步模拟事务：注册的动作只有在
 * afterCommit 回调触发后才执行；没有事务时立即执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AfterCommitExecutorTest {

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void runsImmediatelyWithoutATransaction() {
        List<String> events = new ArrayList<>();

        AfterCommitExecutor.execute(() -> events.add("refresh"));

        assertThat(events).containsExactly("refresh");
    }

    @Test
    void runsOnlyAfterCommitInsideATransaction() {
        TransactionSynchronizationManager.initSynchronization();
        List<String> events = new ArrayList<>();
        events.add("write-db");

        AfterCommitExecutor.execute(() -> events.add("refresh"));

        assertThat(events).containsExactly("write-db");

        List<TransactionSynchronization> synchronizations =
                TransactionSynchronizationManager.getSynchronizations();
        assertThat(synchronizations).hasSize(1);

        // 回滚路径：Spring 不会调用 afterCommit，缓存不会被写入未提交的数据
        synchronizations.get(0).afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(events).containsExactly("write-db");

        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        AfterCommitExecutor.execute(() -> events.add("refresh"));
        TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
        assertThat(events).containsExactly("write-db", "refresh");
    }
}
