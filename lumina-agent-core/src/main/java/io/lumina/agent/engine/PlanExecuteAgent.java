package io.lumina.agent.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.util.JsonUtils;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import io.agentscope.core.tool.Toolkit;
import io.lumina.agent.event.AgentEventTranslator;
import io.lumina.agent.event.StreamChunkProjector;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plan-Execute Agent（引擎层组合实现）
 *
 * <p>AgentScope 1.0.7 无 PlanAgent，本类用两个 ReActAgent 组合实现：
 * <ol>
 *   <li>Plan 阶段：Planner（无工具，输出 JSON 子任务列表）</li>
 *   <li>Execute 阶段：Executor（带工具，逐个执行子任务）</li>
 *   <li>Summarize 阶段：汇总各步结果生成最终答复</li>
 * </ol>
 *
 * @author Lumina Team
 * @since 3.3.0
 */
@Slf4j
public class PlanExecuteAgent {

    private static final String PLANNER_PROMPT = """
            You are a task planning assistant. Break down the user's request into 1-5 actionable sub-tasks.
            Output ONLY a JSON array: [{"step": "description"}, ...]
            No explanations, no markdown fences.
            """;

    private static final String EXECUTOR_PROMPT = """
            You are a task execution agent. Complete the given sub-task using available tools.
            Report the result clearly and concisely.
            """;

    private static final String SUMMARIZER_PROMPT = """
            You are a summarization assistant. Synthesize the execution results of multiple sub-tasks
            into a coherent final answer for the user.
            """;

    private static final int MAX_SUBTASKS = 10;

    private static final Pattern JSON_ARRAY_PATTERN = Pattern.compile("\\[.*]", Pattern.DOTALL);

    private final Model model;
    private final Toolkit toolkit;
    private final String userPrompt;
    private final String systemPrompt;
    private final ObjectMapper objectMapper = JsonUtils.OBJECT_MAPPER;

    /** Trace 采集器（可选，由引擎层注入，用于记录 SUMMARIZE 步骤） */
    private io.lumina.agent.tracing.TraceCollector traceCollector;

    private long totalInputTokens = 0;
    private long totalOutputTokens = 0;

    /**
     * 流式执行时的中间结果收集器（每个 PlanExecuteAgent 实例对应一次执行，线程安全容器）
     */
    private final java.util.List<String> streamResults = java.util.Collections.synchronizedList(new ArrayList<>());

    public PlanExecuteAgent(Model model, Toolkit toolkit, String userPrompt, String systemPrompt) {
        this.model = model;
        this.toolkit = toolkit;
        this.userPrompt = userPrompt;
        this.systemPrompt = systemPrompt != null ? systemPrompt : "You are a helpful AI assistant.";
    }

    /**
     * 注入 Trace 采集器（引擎层调用，用于记录 SUMMARIZE 步骤）
     *
     * @param traceCollector Trace 采集器
     */
    public void setTraceCollector(io.lumina.agent.tracing.TraceCollector traceCollector) {
        this.traceCollector = traceCollector;
    }

    /**
     * 执行 Plan-Execute 流程
     *
     * @return 最终汇总回复
     */
    public Msg execute() {
        // 1. Plan 阶段
        log.info("Plan-Execute: Plan 阶段开始");
        List<String> subTasks = plan();
        log.info("Plan-Execute: 分解出 {} 个子任务", subTasks.size());

        if (subTasks.isEmpty()) {
            // 规划失败，直接用原 prompt 执行
            return executeDirect();
        }

        // 2. Execute 阶段
        List<String> results = new ArrayList<>();
        for (int i = 0; i < subTasks.size(); i++) {
            String task = subTasks.get(i);
            log.info("Plan-Execute: 执行子任务 {}/{}: {}", i + 1, subTasks.size(), task);
            String result = executeSubTask(task, i, subTasks, results);
            results.add(result);
        }

        // 3. Summarize 阶段
        log.info("Plan-Execute: Summarize 阶段");
        Msg summary = summarize(subTasks, results);
        log.info("Plan-Execute: 完成, inputTokens={}, outputTokens={}", totalInputTokens, totalOutputTokens);
        return summary;
    }

    /**
     * 流式执行 Plan-Execute 流程
     *
     * <p>阶段事件流：
     * <ol>
     *   <li>emit 子任务规划（type=REASONING_CHUNK，每条一行）</li>
     *   <li>逐个子任务执行并 emit 进度（type=ACTING_CHUNK）</li>
     *   <li>最终汇总（type=FINAL，last=true）</li>
     * </ol>
     *
     * @return StreamChunk 流
     * @since 3.3.1
     */
    public Flux<StreamChunk> executeStream() {
        // 规划是 agent.call().block() 另起的 Reactor 链，Trace 只能从线程上读到：流式路径上由这里带过去
        //（执行与汇总在组合流里，Reactor Context 自带）。不带的话规划这一次模型调用记不到——推理链没有步骤、账本没有行
        return Flux.deferContextual(ctxView -> {
            io.lumina.agent.tracing.TraceContext trace =
                    ctxView.getOrDefault(io.lumina.agent.tracing.TraceContext.KEY, null);
            return Mono.fromCallable(() -> io.lumina.agent.tracing.TraceCollector.withCurrentContext(trace, this::plan))
                    .flatMapMany(subTasks -> {
                        if (subTasks.isEmpty()) {
                            // 规划失败，降级为直接流式执行
                            log.warn("Plan-Execute 流式: 规划失败，降级为直接执行");
                            return executeDirectStream();
                        }

                        log.info("Plan-Execute 流式: 分解出 {} 个子任务", subTasks.size());

                        // 1. 先推送规划结果
                        Flux<StreamChunk> planFlux = Flux.fromStream(subTasks.stream()
                                .map(t -> new StreamChunk(StreamEventType.REASONING_CHUNK,
                                        "📋 " + t, false)));

                        // 2. 逐个子任务执行（串行，保持依赖顺序）
                        Flux<StreamChunk> execFlux = Flux.fromIterable(subTasks)
                                .index()
                                .concatMap(tuple -> {
                                    int idx = tuple.getT1().intValue();
                                    String task = tuple.getT2();
                                    List<String> prev = new ArrayList<>(streamResults);
                                    return executeSubTaskStream(task, idx, subTasks.size(), prev)
                                            .doOnNext(chunk -> {
                                                if (StreamEventType.AGENT_RESULT.equals(chunk.type())
                                                        || StreamEventType.FINAL.equals(chunk.type())) {
                                                    if (chunk.content() != null) {
                                                        streamResults.add(chunk.content());
                                                    }
                                                }
                                            });
                                });

                        // 3. 汇总阶段
                        Flux<StreamChunk> summaryFlux = Flux.defer(() -> {
                            List<String> results = new ArrayList<>(streamResults);
                            return summarizeStream(subTasks, results);
                        });

                        return Flux.concat(planFlux, execFlux, summaryFlux);
                    })
                    .onErrorResume(e -> {
                        log.error("Plan-Execute 流式执行失败", e);
                        return Flux.just(new StreamChunk(StreamEventType.ERROR,
                                e.getMessage() != null ? e.getMessage() : "Plan-Execute 流式失败", true));
                    });
        });
    }

    /**
     * 流式执行单个子任务（emit 进度标题 + Agent 流式结果）
     */
    private Flux<StreamChunk> executeSubTaskStream(String task, int index, int total,
                                                    List<String> prevResults) {
        ReActAgent executor = ReActAgent.builder()
                .name("Executor-" + (index + 1))
                .sysPrompt(EXECUTOR_PROMPT)
                .model(model)
                .toolkit(toolkit)
                .build();

        StringBuilder prompt = new StringBuilder();
        prompt.append("Sub-task ").append(index + 1).append(": ").append(task);
        if (!prevResults.isEmpty()) {
            prompt.append("\n\nPrevious results:\n");
            for (int i = 0; i < prevResults.size(); i++) {
                prompt.append("Step ").append(i + 1).append(" result: ")
                        .append(prevResults.get(i)).append("\n");
            }
        }

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(prompt.toString()).build();

        // 子任务进度标题
        StreamChunk progress = new StreamChunk(StreamEventType.ACTING_CHUNK,
                "▶ 子任务 " + (index + 1) + "/" + total + ": " + task + "\n", false);

        return Flux.concat(
                Flux.just(progress),
                projectEvents(asSubAgent(executor.streamEvents(List.of(userMsg))))
                        .doOnNext(c -> {
                            if (c.content() != null && !c.content().isBlank()) {
                                log.debug("Plan-Execute 流式: 子任务 {}/{} chunk type={}",
                                        index + 1, total, c.type());
                            }
                        })
                        .doOnComplete(() -> log.info("Plan-Execute 流式: 子任务 {}/{} 完成", index + 1, total))
        );
    }

    /**
     * 流式汇总
     */
    private Flux<StreamChunk> summarizeStream(List<String> subTasks, List<String> results) {
        ReActAgent summarizer = ReActAgent.builder()
                .name("Summarizer")
                .sysPrompt(SUMMARIZER_PROMPT + "\n\nOriginal context: " + systemPrompt)
                .model(model)
                .toolkit(new Toolkit())
                .build();

        StringBuilder prompt = new StringBuilder();
        prompt.append("Original request: ").append(userPrompt).append("\n\n");
        prompt.append("Sub-task execution results:\n");
        for (int i = 0; i < subTasks.size(); i++) {
            prompt.append("Step ").append(i + 1).append(" [").append(subTasks.get(i)).append("]:\n");
            String r = i < results.size() ? results.get(i) : "(no result)";
            prompt.append(r).append("\n\n");
        }
        prompt.append("Please synthesize these results into a final answer.");

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(prompt.toString()).build();
        log.info("Plan-Execute 流式: Summarize 阶段开始");

        return projectEvents(asSubAgent(summarizer.streamEvents(List.of(userMsg))))
                .map(c -> {
                    // Summarizer 的最后一个 chunk 标记为 FINAL + last
                    if (StreamEventType.FINAL.equals(c.type()) && !c.last()) {
                        return new StreamChunk(StreamEventType.FINAL, c.content(), true);
                    }
                    return c;
                });
    }

    /**
     * 组合流里的执行器 / 汇总是自己起的子 Agent：给它们的事件流打上子 Agent 的记号，成本归因才知道这些模型调用
     * 不是主 Agent 发起的（同步路径上它们经线程上的 Trace 进入、天然是子 Agent；流式路径上经 Reactor Context
     * 进入，按"第一个进入的即主 Agent"会被认成主 Agent）
     */
    private Flux<io.agentscope.core.event.AgentEvent> asSubAgent(Flux<io.agentscope.core.event.AgentEvent> events) {
        return events.contextWrite(ctx -> ctx.put(io.lumina.agent.tracing.LuminaTraceTracer.ORCHESTRATED_SUB_AGENT, true));
    }

    /**
     * 规划失败降级：流式直接执行
     */
    private Flux<StreamChunk> executeDirectStream() {
        ReActAgent agent = ReActAgent.builder()
                .name("FallbackAgent")
                .sysPrompt(systemPrompt)
                .model(model)
                .toolkit(toolkit)
                .build();

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(userPrompt).build();
        return projectEvents(agent.streamEvents(List.of(userMsg)))
                .map(c -> {
                    if (StreamEventType.FINAL.equals(c.type()) && !c.last()) {
                        return new StreamChunk(StreamEventType.FINAL, c.content(), true);
                    }
                    return c;
                });
    }

    /**
     * AgentScope 细粒度事件 → AgentEvent → 旧协议 StreamChunk（与 engine 共享同一翻译）
     *
     * <p>翻译器有状态（累积工具结果、生成消息 ID），每次订阅各用一个实例。
     */
    private Flux<StreamChunk> projectEvents(Flux<io.agentscope.core.event.AgentEvent> events) {
        return Flux.defer(() -> {
            AgentEventTranslator translator = new AgentEventTranslator();
            return events.concatMapIterable(translator::translate).mapNotNull(StreamChunkProjector::project);
        });
    }

    /**
     * Plan 阶段：Planner 分解任务
     */
    private List<String> plan() {
        ReActAgent planner = ReActAgent.builder()
                .name("Planner")
                .sysPrompt(PLANNER_PROMPT + "\n\nContext: " + systemPrompt)
                .model(model)
                .toolkit(new Toolkit())  // 空工具集
                .build();

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(
                "Break down this request into sub-tasks:\n" + userPrompt).build();

        Msg response = planner.call(List.of(userMsg)).block();
        if (response == null || response.getTextContent() == null) {
            log.warn("Plan-Execute: Planner 返回空响应");
            return List.of();
        }
        accumulateTokens(response.getChatUsage());

        return parseSubTasks(response.getTextContent());
    }

    /**
     * Execute 阶段：Executor 执行单个子任务
     */
    private String executeSubTask(String task, int index, List<String> allTasks, List<String> prevResults) {
        ReActAgent executor = ReActAgent.builder()
                .name("Executor-" + (index + 1))
                .sysPrompt(EXECUTOR_PROMPT)
                .model(model)
                .toolkit(toolkit)
                .build();

        StringBuilder prompt = new StringBuilder();
        prompt.append("Sub-task ").append(index + 1).append(": ").append(task);

        // 附带前序结果作为上下文
        if (!prevResults.isEmpty()) {
            prompt.append("\n\nPrevious results:\n");
            for (int i = 0; i < prevResults.size(); i++) {
                prompt.append("Step ").append(i + 1).append(" result: ").append(prevResults.get(i)).append("\n");
            }
        }

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(prompt.toString()).build();
        Msg response = executor.call(List.of(userMsg)).block();
        if (response == null || response.getTextContent() == null) {
            return "(no result)";
        }
        accumulateTokens(response.getChatUsage());
        return response.getTextContent();
    }

    /**
     * Summarize 阶段：汇总各步结果
     */
    private Msg summarize(List<String> subTasks, List<String> results) {
        ReActAgent summarizer = ReActAgent.builder()
                .name("Summarizer")
                .sysPrompt(SUMMARIZER_PROMPT + "\n\nOriginal context: " + systemPrompt)
                .model(model)
                .toolkit(new Toolkit())
                .build();

        StringBuilder prompt = new StringBuilder();
        prompt.append("Original request: ").append(userPrompt).append("\n\n");
        prompt.append("Sub-task execution results:\n");
        for (int i = 0; i < subTasks.size(); i++) {
            prompt.append("Step ").append(i + 1).append(" [").append(subTasks.get(i)).append("]:\n");
            prompt.append(results.get(i)).append("\n\n");
        }
        prompt.append("Please synthesize these results into a final answer.");

        String summarizeInput = prompt.toString();
        long startTime = System.currentTimeMillis();

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(summarizeInput).build();
        Msg response = summarizer.call(List.of(userMsg)).block();

        long duration = System.currentTimeMillis() - startTime;

        // Trace 埋点：SUMMARIZE 步骤
        if (traceCollector != null) {
            io.lumina.agent.tracing.TraceContext ctx = traceCollector.getCurrentContext();
            String output = response != null ? response.getTextContent() : "汇总失败";
            traceCollector.recordSummarizeStep(ctx, summarizeInput, output, duration);
        }

        if (response == null) {
            // 降级：拼接所有结果
            String fallback = String.join("\n\n", results);
            return Msg.builder().role(MsgRole.ASSISTANT).textContent(fallback).build();
        }
        accumulateTokens(response.getChatUsage());
        return response;
    }

    /**
     * 规划失败降级：直接执行（等同普通 ReAct）
     */
    private Msg executeDirect() {
        log.warn("Plan-Execute: 规划失败，降级为直接执行");
        ReActAgent agent = ReActAgent.builder()
                .name("FallbackAgent")
                .sysPrompt(systemPrompt)
                .model(model)
                .toolkit(toolkit)
                .build();

        Msg userMsg = Msg.builder().role(MsgRole.USER).textContent(userPrompt).build();
        Msg response = agent.call(List.of(userMsg)).block();
        accumulateTokens(response != null ? response.getChatUsage() : null);
        return response != null ? response
                : Msg.builder().role(MsgRole.ASSISTANT).textContent("执行失败").build();
    }

    /**
     * 解析 Planner 输出的 JSON 子任务列表
     */
    private List<String> parseSubTasks(String text) {
        // 提取 JSON 数组部分
        Matcher matcher = JSON_ARRAY_PATTERN.matcher(text);
        if (!matcher.find()) {
            log.warn("Plan-Execute: Planner 输出未找到 JSON 数组: {}", text.substring(0, Math.min(200, text.length())));
            return List.of();
        }

        String json = matcher.group();
        try {
            List<Map<String, Object>> items = objectMapper.readValue(json, new TypeReference<>() {});
            List<String> tasks = new ArrayList<>();
            for (Map<String, Object> item : items) {
                Object step = item.get("step");
                if (step != null) {
                    tasks.add(step.toString());
                }
                if (tasks.size() >= MAX_SUBTASKS) {
                    break;
                }
            }
            return tasks;
        } catch (Exception e) {
            log.warn("Plan-Execute: 解析子任务 JSON 失败: {}", e.getMessage());
            return List.of();
        }
    }

    private void accumulateTokens(ChatUsage usage) {
        if (usage != null) {
            totalInputTokens += usage.getInputTokens();
            totalOutputTokens += usage.getOutputTokens();
        }
    }

    public long getTotalInputTokens() {
        return totalInputTokens;
    }

    public long getTotalOutputTokens() {
        return totalOutputTokens;
    }
}
