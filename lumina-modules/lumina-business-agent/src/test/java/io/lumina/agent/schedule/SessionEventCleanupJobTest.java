package io.lumina.agent.schedule;

import io.lumina.agent.service.SessionJournalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 会话事件日志清理任务单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class SessionEventCleanupJobTest {

    private SessionJournalService sessionJournalService;
    private SessionEventCleanupJob job;

    @BeforeEach
    void setUp() {
        sessionJournalService = mock(SessionJournalService.class);
        job = new SessionEventCleanupJob(sessionJournalService);
    }

    @Test
    void cleanupDeletesWithConfiguredRetention() {
        ReflectionTestUtils.setField(job, "retentionDays", 90);

        job.cleanup();

        verify(sessionJournalService).cleanupExpired(90);
    }

    @Test
    void nonPositiveRetentionMeansKeepForever() {
        ReflectionTestUtils.setField(job, "retentionDays", 0);

        job.cleanup();

        verify(sessionJournalService, never()).cleanupExpired(0);
    }

    @Test
    void cleanupFailureDoesNotEscapeTheScheduler() {
        ReflectionTestUtils.setField(job, "retentionDays", 30);
        org.mockito.Mockito.when(sessionJournalService.cleanupExpired(30))
                .thenThrow(new IllegalStateException("数据库不可用"));

        // 定时线程上不能抛出：抛出会让后续调度停掉
        assertThatCode(job::cleanup).doesNotThrowAnyException();
    }
}
