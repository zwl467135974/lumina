package io.lumina.agent.tool;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.lumina.agent.tool.security.ToolApprovalPort;
import io.lumina.agent.tool.security.ToolDecision;
import io.lumina.agent.tool.security.ToolExecutionContext;
import io.lumina.agent.tool.security.ToolExecutionInterceptor;
import io.lumina.agent.tool.security.ToolSecurityPipeline;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工具适配器两段执行的安全语义测试（v3.15.0）
 *
 * <p>覆盖：人工审批等待不消耗工具执行超时；批准后执行段仍受超时约束；
 * 拒绝不执行工具；等待期间流被取消时等待被中断、按未批准处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ToolDefinitionToAgentToolAdapterApprovalTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private AtomicInteger executions;
    private ToolDefinition tool;

    @BeforeEach
    void setUp() {
        executions = new AtomicInteger();
        tool = ToolDefinition.create("util.httpRequest", "HTTP 请求", "util.http",
                params -> {
                    executions.incrementAndGet();
                    return "done";
                });
    }

    /** 安全管线：拦截器一律 ASK → 审批端口 */
    private ToolSecurityPipeline pipeline(ToolApprovalPort port) {
        ToolExecutionInterceptor ask = new ToolExecutionInterceptor() {
            @Override
            public ToolDecision beforeExecute(ToolExecutionContext context) {
                return ToolDecision.ask("该操作会修改数据或对外发起请求");
            }

            @Override
            public int getOrder() {
                return 0;
            }
        };
        return new ToolSecurityPipeline(List.of(ask), List.of(), port);
    }

    private Mono<ToolResultBlock> call(ToolApprovalPort port, long executionTimeoutMs) {
        ToolDefinitionToAgentToolAdapter adapter = new ToolDefinitionToAgentToolAdapter(
                tool, null, null, null, executionTimeoutMs, pipeline(port));
        return adapter.callAsync(ToolCallParam.builder()
                .input(Map.of("url", "https://example.com"))
                .build());
    }

    private String textOf(ToolResultBlock result) {
        return result.getOutput().stream()
                .map(b -> b instanceof TextBlock tb ? tb.getText() : String.valueOf(b))
                .collect(Collectors.joining());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void approvalWaitDoesNotConsumeExecutionTimeout() {
        long approvalWaitMs = 900L;
        ToolApprovalPort slowApproval = (context, reason) -> {
            sleep(approvalWaitMs);
            return true;
        };

        // 工具执行超时只有 300ms：审批等待若计入超时，调用会被判超时（v3.14 及之前的缺陷）
        ToolResultBlock result = call(slowApproval, 300).block(WAIT);

        assertThat(result).isNotNull();
        assertThat(textOf(result)).isEqualTo("done");
        assertThat(executions.get()).isEqualTo(1);
    }

    @Test
    void executionTimeoutStillAppliesAfterApproval() {
        tool = ToolDefinition.create("util.slow", "慢工具", "util",
                params -> {
                    executions.incrementAndGet();
                    sleep(1500L);
                    return "late";
                });

        ToolResultBlock result = call((context, reason) -> true, 300).block(WAIT);

        assertThat(result).isNotNull();
        assertThat(textOf(result)).contains("工具执行超时（0s）: util.slow", "Your input was: {\"url\"");
        assertThat(result.getState()).isEqualTo(io.agentscope.core.message.ToolResultState.ERROR);
    }

    @Test
    void rejectedApprovalNeverExecutesTool() {
        ToolResultBlock result = call((context, reason) -> false, 5000).block(WAIT);

        assertThat(result).isNotNull();
        assertThat(textOf(result)).contains("未获批准", "该操作会修改数据或对外发起请求");
        assertThat(executions.get()).isZero();
    }

    @Test
    void cancellationDuringApprovalWaitInterruptsWaitingAndCountsAsNotApproved() throws Exception {
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch waiting = new CountDownLatch(1);
        ToolApprovalPort blocking = (context, reason) -> {
            waiting.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.set(true);
                return false;
            }
            return true;
        };

        Disposable subscription = call(blocking, 60000).subscribe(r -> {
        }, e -> {
        });
        assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();

        // 用户关闭页面：流被取消 → 前置段的审批等待被中断
        subscription.dispose();

        long deadline = System.currentTimeMillis() + 5000;
        while (!interrupted.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertThat(interrupted).as("取消应中断审批等待").isTrue();

        // 中断后按未批准处理：工具不执行
        Thread.sleep(200L);
        assertThat(executions.get()).isZero();
    }

    @Test
    void approvalWaitAndToolExecutionRunOnVirtualThreads() {
        AtomicBoolean approvalVirtual = new AtomicBoolean();
        AtomicBoolean executeVirtual = new AtomicBoolean();
        tool = ToolDefinition.create("util.virtual", "虚拟线程检查", "util", params -> {
            executeVirtual.set(Thread.currentThread().isVirtual());
            return "ok";
        });

        ToolResultBlock result = call((context, reason) -> {
            approvalVirtual.set(Thread.currentThread().isVirtual());
            return true;
        }, 5000).block(WAIT);

        assertThat(result).isNotNull();
        assertThat(approvalVirtual).as("审批等待不应占用 boundedElastic 平台线程（并发等待会挤占响应式线程池）").isTrue();
        assertThat(executeVirtual).as("工具执行应在虚拟线程上").isTrue();
    }

    @Test
    void securityContextCarriesCallerIdentity() {
        AtomicReference<ToolExecutionContext> seen = new AtomicReference<>();
        ToolApprovalPort capture = (context, reason) -> {
            seen.set(context);
            return true;
        };

        call(capture, 5000).block(WAIT);

        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().getToolName()).isEqualTo("util.httpRequest");
        assertThat(seen.get().getParamsJson()).contains("example.com");
    }
}
