package io.lumina.agent.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.tracing.TraceCollector;
import io.lumina.agent.tracing.TraceContext;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AgentTypeHandler#stream} 的默认实现：在工作线程上同步执行，回复整段作为一个 FINAL 分片到达
 *
 * <p>真实进程冒烟抓到的缺口：只实现 execute 的编排类类型（多 Agent）从流式入口进来时，实现里的
 * agent.call().block() 另起的 Reactor 链上没有这次执行的 Trace，工作线程上也没有——主管、专家、汇总的模型调用
 * 一条都记不到（推理链没有步骤、成本账本没有行）。默认实现要把 Reactor Context 里的 Trace 带到工作线程上。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentTypeHandlerStreamContextTest {

    private final TraceCollector collector = new TraceCollector(new ObjectMapper());

    @AfterEach
    void tearDown() {
        collector.clearCurrentContext();
    }

    /** 只实现 execute 的类型；execute 里记下线程上看到的 Trace 与执行线程 */
    private AgentTypeHandler handler(AtomicReference<TraceContext> seen, AtomicReference<Thread> worker) {
        return new AgentTypeHandler() {
            @Override
            public String type() {
                return "orchestrating";
            }

            @Override
            public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
                // 编排器在这里 agent.call().block()：Tracer 兜底读的就是线程上的 Trace
                seen.set(collector.getCurrentContext());
                worker.set(Thread.currentThread());
                return Msg.builder().role(MsgRole.ASSISTANT).textContent("完成").build();
            }
        };
    }

    @Test
    void carriesTheTraceFromTheReactorContextToTheWorkerThread() {
        TraceContext trace = new TraceContext();
        AtomicReference<TraceContext> seen = new AtomicReference<>();
        AtomicReference<Thread> worker = new AtomicReference<>();

        List<StreamChunk> chunks = handler(seen, worker)
                .stream(new AgentConfig(), List.of(), "任务", null)
                .contextWrite(ctx -> ctx.put(TraceContext.KEY, trace))
                .collectList()
                .block();

        assertThat(worker.get()).isNotSameAs(Thread.currentThread());
        assertThat(seen.get()).isSameAs(trace);
        assertThat(chunks).extracting(StreamChunk::type).containsExactly(StreamEventType.FINAL);
        assertThat(chunks.get(0).content()).isEqualTo("完成");
        assertThat(chunks.get(0).last()).isTrue();
        // 订阅线程上没有留下东西
        assertThat(collector.getCurrentContext()).isNull();
    }

    @Test
    void withoutATraceInTheReactorContextTheWorkerThreadSeesNone() {
        AtomicReference<TraceContext> seen = new AtomicReference<>();

        handler(seen, new AtomicReference<>()).stream(new AgentConfig(), List.of(), "任务", null)
                .collectList()
                .block();

        assertThat(seen.get()).isNull();
    }

    @Test
    void emptyReplyBecomesAnErrorInsteadOfASilentEmptyStream() {
        AgentTypeHandler silent = new AgentTypeHandler() {
            @Override
            public String type() {
                return "silent";
            }

            @Override
            public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
                return null;
            }
        };

        assertThatThrownBy(() -> silent.stream(new AgentConfig(), List.of(), "任务", null)
                .contextWrite(ctx -> ctx.put(TraceContext.KEY, new TraceContext()))
                .collectList()
                .block())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("LLM 返回空响应");
    }
}
