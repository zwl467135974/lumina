package io.lumina.agent.engine.impl;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.Model;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.RAGMode;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.lumina.agent.rag.ScopedRetrieval;
import io.agentscope.core.tool.Toolkit;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.config.RagProperties;
import io.lumina.agent.engine.AgentExecutionEngine;
import io.lumina.agent.engine.AgentRuntime;
import io.lumina.agent.engine.AgentTypeHandler;
import io.lumina.agent.engine.AgentTypeRegistry;
import io.lumina.agent.engine.PlanExecuteAgent;
import io.lumina.agent.engine.ProviderFailover;
import io.lumina.agent.event.AgentEventTranslator;
import io.lumina.agent.event.AgentTurnEvent;
import io.lumina.agent.event.StreamChunkProjector;
import io.lumina.agent.hook.AgentLifecycleHook;
import io.lumina.agent.hook.HookDecision;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.agent.loader.ConfigLoader;
import io.lumina.agent.loader.PromptLoader;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.MultimodalContent;
import io.lumina.agent.model.MultimodalDocument;
import io.lumina.agent.model.MultimodalImage;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.monitor.ToolCircuitBreaker;
import io.lumina.agent.monitor.ToolInvocationRecorder;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.agent.tool.ToolDefinition;
import io.lumina.agent.tool.ToolDefinitionToAgentToolAdapter;
import io.lumina.agent.tool.ToolNamespace;
import io.lumina.agent.util.ContextPruner;
import io.lumina.agent.util.JsonUtils;
import io.lumina.agent.util.TokenEstimator;
import io.lumina.common.core.BaseContext;
import io.micrometer.observation.annotation.Observed;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Agent 执行引擎默认实现
 *
 * <p>基于 AgentScope 的 Agent 执行引擎实现。
 * <p>支持 ReAct Agent 模式,集成 LLM 和工具调用。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class DefaultAgentExecutionEngine implements AgentExecutionEngine {

    private static final int MODEL_CACHE_MAX_SIZE = 50;

    private static final int TOOLKIT_CACHE_MAX_SIZE = 100;

    private static final long CACHE_EXPIRE_MINUTES = 30;

    private final Cache<String, Model> modelCache = Caffeine.newBuilder()
            .maximumSize(MODEL_CACHE_MAX_SIZE)
            .expireAfterAccess(CACHE_EXPIRE_MINUTES, TimeUnit.MINUTES)
            .recordStats()
            .build();

    private final Cache<Long, Toolkit> toolkitCache = Caffeine.newBuilder()
            .maximumSize(TOOLKIT_CACHE_MAX_SIZE)
            .expireAfterAccess(CACHE_EXPIRE_MINUTES, TimeUnit.MINUTES)
            .recordStats()
            .build();

    private final ConfigLoader configLoader;
    private final PromptLoader promptLoader;
    private final MemoryManager memoryManager;
    private final LuminaAgentProperties agentProperties;
    private final ChatModelFactory chatModelFactory;
    private final LlmResilienceWrapper llmResilience;
    private final ApplicationContext applicationContext;

    @Nullable
    private final EnhancedToolManager enhancedToolManager;

    @Nullable
    private final ToolInvocationRecorder toolInvocationRecorder;

    @Nullable
    private final ToolCircuitBreaker toolCircuitBreaker;

    @Nullable
    private final io.micrometer.core.instrument.MeterRegistry meterRegistry;

    @Nullable
    private final Knowledge knowledge;

    @Nullable
    private final RagProperties ragProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.service.ReflectiveMemoryService reflectiveMemoryService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.tracing.TraceCollector traceCollector;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.service.ContextSummarizer contextSummarizer;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.service.ModelRouter modelRouter;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.tool.security.ToolSecurityPipeline toolSecurityPipeline;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.tool.spill.ToolResultSpiller toolResultSpiller;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.hook.AgentHookInvoker hookInvoker;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.steering.SteeringMessageStore steeringMessageStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.tool.security.ReadOnlyToolClassifier readOnlyClassifier;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.tool.spill.HistorySpiller historySpiller;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.service.SkillCatalogProvider skillCatalogProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    /**
     * Agent 类型分发注册表（同步 / 流式两条路径共用；内置类型在构造时登记）
     */
    private final AgentTypeRegistry agentTypes = new AgentTypeRegistry();

    /**
     * 交给 Agent 类型执行器的受治理运行时能力（见 {@link AgentRuntime}）
     */
    private final AgentRuntime agentRuntime = new AgentRuntime() {
        @Override
        public AgentConfig.LLMConfig llmConfig(AgentConfig config) {
            return resolveLlmConfig(config);
        }

        @Override
        public Model model(AgentConfig config) {
            return buildModelFromConfig(resolveLlmConfig(config));
        }

        @Override
        public Toolkit toolkit(AgentConfig config) {
            return resolveToolkit(config);
        }

        @Override
        public Msg invoke(Mono<Msg> call) {
            return llmResilience.execute("agent-call", () -> injectTraceContext(call).block());
        }
    };

    public DefaultAgentExecutionEngine(
            ConfigLoader configLoader,
            PromptLoader promptLoader,
            MemoryManager memoryManager,
            LuminaAgentProperties agentProperties,
            ChatModelFactory chatModelFactory,
            LlmResilienceWrapper llmResilience,
            ApplicationContext applicationContext,
            @Nullable EnhancedToolManager enhancedToolManager,
            @Nullable ToolInvocationRecorder toolInvocationRecorder,
            @Nullable ToolCircuitBreaker toolCircuitBreaker,
            @Nullable io.micrometer.core.instrument.MeterRegistry meterRegistry,
            @Nullable Knowledge knowledge,
            @Nullable RagProperties ragProperties) {
        this.configLoader = configLoader;
        this.promptLoader = promptLoader;
        this.memoryManager = memoryManager;
        this.agentProperties = agentProperties;
        this.chatModelFactory = chatModelFactory;
        this.llmResilience = llmResilience;
        this.applicationContext = applicationContext;
        this.enhancedToolManager = enhancedToolManager;
        this.toolInvocationRecorder = toolInvocationRecorder;
        this.toolCircuitBreaker = toolCircuitBreaker;
        this.meterRegistry = meterRegistry;
        this.knowledge = knowledge;
        this.ragProperties = ragProperties;
        registerBuiltinAgentTypes();
        watchToolRegistry();
    }

    /**
     * Agent 类型分发注册表
     */
    public AgentTypeRegistry agentTypes() {
        return agentTypes;
    }

    /**
     * 内置 Agent 类型的登记：类型 → 执行器
     */
    private void registerBuiltinAgentTypes() {
        String source = AgentTypeRegistry.BUILTIN_SOURCE;
        agentTypes.register(AgentTypeRegistry.DEFAULT_TYPE, new ReactHandler(), source);
        agentTypes.register("planandexecute", new PlanAndExecuteHandler(), source);
        agentTypes.register("multiagent", new MultiAgentHandler(), source);
    }

    /**
     * 工具集变化 → 清全部 Agent 的 Toolkit 缓存
     *
     * <p>Toolkit 按 agentId 缓存 30 分钟，工具在运行期增删（插件装卸、MCP 工具变化）时，
     * 已缓存的 Toolkit 里还是旧的工具集。此前没有任何失效机制（技术债：toolkitCache 无全局失效），
     * 现在由工具注册表的变化事件统一清掉——重建 Toolkit 很便宜，按影响面精确失效不值得。
     */
    private void watchToolRegistry() {
        if (enhancedToolManager == null) {
            return;
        }
        ToolNamespace namespace = enhancedToolManager.registry();
        if (namespace == null) {
            return;
        }
        namespace.addListener(change -> {
            long stale = toolkitCache.estimatedSize();
            toolkitCache.invalidateAll();
            if (stale > 0) {
                log.info("工具集变化（{} {}，来源 {}），已清除 {} 个 Agent 的 Toolkit 缓存",
                        change.type(), change.key(), change.source(), stale);
            } else {
                log.debug("工具集变化（{} {}，来源 {}）", change.type(), change.key(), change.source());
            }
        });
    }

    @Override
    public Mono<ExecuteResult> execute(String businessType, String task, AgentConfig config, String conversationId) {
        return Mono.fromCallable(() -> executeSync(businessType, task, config, conversationId))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
    }

    @Override
    @Observed(name = "agent.execute", contextualName = "agent-sync-execution")
    public ExecuteResult executeSync(String businessType, String task, AgentConfig config, String conversationId) {
        return executeSyncInternal(businessType, task, Collections.emptyList(), config, conversationId, null);
    }

    /**
     * 执行多模态 Agent（支持图片 + 文档，阻塞等待结果）
     *
     * @since 3.3.0
     */
    @Override
    @Observed(name = "agent.execute.multimodal", contextualName = "agent-multimodal-execution")
    public ExecuteResult executeMultimodalSync(String businessType, String task, List<MultimodalContent> contents,
                                               AgentConfig config, String conversationId) {
        return executeSyncInternal(businessType, task, contents, config, conversationId, null);
    }

    /**
     * 续跑一次中断的执行（C5）：上下文用 {@code resume.contextMessages()}（上次中断处的还原 + 续跑说明），
     * 不加载历史记忆、不重新保存用户消息；结果未知的工具调用由 Tracer 的续跑守卫拦下
     */
    @Override
    @Observed(name = "agent.execute.resume", contextualName = "agent-resume-execution")
    public ExecuteResult resumeSync(String businessType, String task, AgentConfig config, String conversationId,
                                    io.lumina.agent.journal.ResumeContext resume) {
        if (resume == null) {
            throw new IllegalArgumentException("resumeSync 需要续跑上下文");
        }
        return executeSyncInternal(businessType, task, Collections.emptyList(), config, conversationId, resume);
    }

    private ExecuteResult executeSyncInternal(String businessType, String task, List<MultimodalContent> contents,
                                             AgentConfig config, String conversationId,
                                             io.lumina.agent.journal.ResumeContext resume) {
        long startTime = System.currentTimeMillis();
        BaseContext.setConversationId(conversationId);
        BaseContext.setSessionMode(effectiveSessionMode(config));

        // 启动 Trace（引擎层管理生命周期，Tracer 通过 Reactor Context 复用）
        io.lumina.agent.tracing.TraceContext traceCtx = null;
        if (traceCollector != null) {
            traceCtx = traceCollector.startTrace(businessType);
            traceCtx.setInputText(task);
            traceCtx.setConversationUuid(conversationId);
            traceCtx.setTaskUuid(io.lumina.common.core.BaseContext.getTaskUuid());
            traceCtx.setResume(resume);
            if (config != null) {
                traceCtx.setAgentName(config.getAgentName());
                traceCtx.setAgentType(config.getAgentType());
                traceCtx.setAgentId(config.getAgentId());
            }
        }

        try {
            int contentCount = contents != null ? contents.size() : 0;
            log.info("开始执行 Agent: businessType={}, task={}, contentCount={}, conversationId={}",
                    businessType, task, contentCount, conversationId);

            // 加载配置；提示词模板解析成系统提示后写进副本，引擎内一律读副本
            //（ConfigLoader 缓存的共享实例与调用方传入的配置都不被改写，模型路由也只改副本）
            AgentConfig agentConfig = withSystemPrompt(
                    config != null ? config : configLoader.loadConfig(businessType), businessType);

            publishTurn(AgentTurnEvent.started(businessType, agentConfig.getAgentId(),
                    agentConfig.getAgentName(), conversationId, false));

            // 决策型生命周期 Hook（v3.14 批次 3.1）：UserPromptSubmit（拒绝终止回合/替换输入/
            // 附加上下文，在模型路由前生效——替换后的输入参与复杂度路由）+ SessionStart（首轮注入会话级上下文）。
            // 续跑（C5）不重新开一轮：上下文是上次中断处的还原 + 续跑说明，不再经过这两类钩子与转向消息
            ConversationHistory history = ConversationHistory.NONE;
            if (resume == null) {
                // 本轮开始时的会话历史快照（已剔除在途的当前用户消息）：钩子的首轮判断与历史装填共用这一份
                history = loadConversationHistory(conversationId, task);
                task = applyUserPromptHook(businessType, task, agentConfig, conversationId, false);
                task = applySessionStartHook(businessType, task, agentConfig, conversationId, history);
                task = appendPendingSteering(task, conversationId);
            }

            // 动态模型路由（可选）：根据复杂度选择模型
            String modelBeforeRoute = agentConfig.getLlmConfig() != null ? agentConfig.getLlmConfig().getModelName() : null;
            String modelAfterRoute = null;
            boolean routerConfigured = modelRouter != null;
            if (routerConfigured) {
                AgentConfig.LLMConfig routed = modelRouter.route(task, agentConfig);
                if (routed != null) {
                    agentConfig.setLlmConfig(routed);
                    modelAfterRoute = routed.getModelName();
                }
            }

            // 补充 Trace agent 信息（config 加载后）
            if (traceCtx != null && config == null) {
                traceCtx.setAgentName(agentConfig.getAgentName());
                traceCtx.setAgentType(agentConfig.getAgentType());
                traceCtx.setAgentId(agentConfig.getAgentId());
            }
            // 推理链开始即落库：执行中可见（按步骤刷新进度），收尾时更新为终态
            if (traceCollector != null) {
                traceCollector.traceRunning(traceCtx);
            }

            // 模型路由是审计面要能回答的 AI 事件（这次执行用的哪个模型、是不是路由换过的）
            if (routerConfigured && traceCollector != null) {
                traceCollector.auditModelRoute(traceCtx, modelBeforeRoute, modelAfterRoute);
            }

            // 用户消息：净化后的任务文本（超长截断 + 注入过滤）。提示词模板不拼进用户消息——它只走系统提示
            String userPrompt = promptLoader.sanitize(task);

            // 构建上下文消息（含历史记忆 + 长期记忆）；续跑直接用上次中断处还原的上下文 + 续跑说明
            List<Msg> contextMessages = resume != null
                    ? new ArrayList<>(resume.contextMessages())
                    : buildContextMessages(conversationId, history, userPrompt, contents, agentConfig);

            // 执行 Agent（上下文溢出时紧急压缩后重试）；
            // 续跑段循环（v3.14 批次 3.1 Stop continue + 3.2 转向消息共享预算）：
            // 优先消费运行中转向（不经 Stop 决策），其次 Stop 钩子判定继续；
            // 防循环上限内；达上限强制结束并告警——展示"未达完成标准"判定不无限烧 Token
            List<Msg> workingMessages = contextMessages;
            Msg agentResponse = executeWithOverflowRecovery(agentConfig, workingMessages);
            String result = responseTextOf(agentResponse);
            int usedContinues = 0;
            boolean hooksActive = hookInvoker != null && hookInvoker.isEnabled();
            boolean steeringActive = isSteeringEnabled() && conversationId != null;
            int maxContinues = segmentContinuesBudget(hooksActive);
            while (usedContinues < maxContinues && (hooksActive || steeringActive)) {
                if (steeringActive) {
                    List<String> steering = steeringMessageStore.drain(conversationId);
                    if (!steering.isEmpty()) {
                        usedContinues++;
                        log.info("转向消息触发续跑（第 {}/{} 段）: conversationId={}, 条数={}",
                                usedContinues, maxContinues, conversationId, steering.size());
                        workingMessages = buildSteeringContinuationMessages(workingMessages, result, steering);
                        agentResponse = executeWithOverflowRecovery(agentConfig, workingMessages);
                        result = responseTextOf(agentResponse);
                        continue;
                    }
                }
                if (!hooksActive) {
                    break;
                }
                HookDecision stopDecision;
                try {
                    stopDecision = hookInvoker.onStop(new AgentLifecycleHook.StopInput(
                            businessType, agentConfig.getAgentId(), agentConfig.getAgentName(),
                            conversationId, result, usedContinues, maxContinues));
                } catch (Exception e) {
                    log.warn("Stop 钩子咨询异常，按允许结束处理: {}", e.getMessage());
                    break;
                }
                if (stopDecision == null || stopDecision.action() != HookDecision.Action.CONTINUE) {
                    break;
                }
                usedContinues++;
                log.info("Stop 钩子判定继续执行（第 {}/{} 次）: reason={}",
                        usedContinues, maxContinues, stopDecision.reason());
                workingMessages = buildStopContinuationMessages(workingMessages, result, stopDecision.reason());
                agentResponse = executeWithOverflowRecovery(agentConfig, workingMessages);
                result = responseTextOf(agentResponse);
            }
            if (usedContinues > 0 && usedContinues == maxContinues) {
                log.warn("续跑达防循环上限（{} 段：转向消息与 Stop continue 共享预算），强制结束回合", maxContinues);
            }

            // 提取 Token 使用量（以推理链逐步记的总和为准，与成本账本同一口径）
            ExecuteResult.TokenUsage tokenUsage = extractTokenUsage(agentResponse, traceCtx);

            // 保存对话记忆（Redis 热记忆）——图片历史卸载：只留引用标记，Base64 本体不进历史；
            // 大消息外存化（v3.13 批次 2.3）：超阈值全文存档、记忆留预览 + artifactId
            if (conversationId != null) {
                // 续跑不重复记用户消息（原执行已经记过），只补这次续跑给出的助手回复
                if (resume == null) {
                    memoryManager.addMemory(conversationId, "user",
                            spillHistory("user", conversationId, task + MultimodalImage.buildReferenceNote(contents)));
                }
                memoryManager.addMemory(conversationId, "assistant",
                        spillHistory("assistant", conversationId, result));
            }

            long duration = System.currentTimeMillis() - startTime;

            log.info("Agent 执行成功: businessType={}, duration={}ms", businessType, duration);

            recordTimer("agent.execution.duration", businessType, "success", duration);

            // 完成 Trace（成功）
            if (traceCtx != null) {
                traceCtx.markSuccess(result);
            }

            publishTurn(AgentTurnEvent.completed(businessType,
                    agentConfig.getAgentId(), agentConfig.getAgentName(), conversationId,
                    false, duration, tokenUsage));

            ExecuteResult executeResult = ExecuteResult.success(result);
            executeResult.setDuration(duration);
            executeResult.setTokenUsage(tokenUsage);

            return executeResult;

        } catch (Exception e) {
            long duration = System.currentTimeMillis() - startTime;
            log.error("Agent 执行失败: businessType={}, error={}", businessType, e.getMessage(), e);

            recordTimer("agent.execution.duration", businessType, "failure", duration);

            // 完成 Trace（失败）
            if (traceCtx != null) {
                traceCtx.markFailed(e.getMessage());
            }

            publishTurn(AgentTurnEvent.failed(businessType,
                    config != null ? config.getAgentId() : null,
                    config != null ? config.getAgentName() : null, conversationId,
                    false, duration, e.getMessage()));

            ExecuteResult executeResult = ExecuteResult.failure(e.getMessage());
            executeResult.setDuration(duration);
            return executeResult;
        } finally {
            // 落库 Trace（异步）
            if (traceCtx != null && traceCollector != null) {
                traceCollector.finishTrace(traceCtx);
            }
            BaseContext.clearConversationId();
            BaseContext.clearSessionMode();
        }
    }

    @Override
    public String getEngineName() {
        return "DefaultAgentExecutionEngine";
    }

    /**
     * 发布轮次事件（观测事件总线，发布失败不影响执行）
     *
     * @since 3.11.0
     */
    private void publishTurn(io.lumina.agent.event.AgentTurnEvent event) {
        if (eventPublisher == null) {
            return;
        }
        try {
            eventPublisher.publishEvent(event);
        } catch (Exception e) {
            log.debug("轮次事件发布失败（不影响执行）: phase={}, error={}",
                    event.phase(), e.getMessage());
        }
    }

    /**
     * 记录执行耗时指标到 Micrometer（Prometheus 抓取）
     *
     * @param metric     指标名（如 agent.execution.duration）
     * @param type       业务类型（tag）
     * @param result     执行结果 success/failure（tag）
     * @param durationMs 耗时毫秒
     */
    private void recordTimer(String metric, String type, String result, long durationMs) {
        if (meterRegistry != null) {
            meterRegistry.timer(metric, "type", type, "result", result)
                    .record(java.time.Duration.ofMillis(durationMs));
        }
    }

    @Override
    @Observed(name = "agent.execute.stream", contextualName = "agent-stream-execution")
    public reactor.core.publisher.Flux<StreamChunk> executeStream(String businessType, String task, AgentConfig config, String conversationId) {
        log.info("开始流式执行 Agent: businessType={}, task={}, conversationId={}", businessType, task, conversationId);
        BaseContext.setConversationId(conversationId);
        BaseContext.setSessionMode(effectiveSessionMode(config));

        // 启动 Trace（同步部分设置，Flux 完成时落库）
        io.lumina.agent.tracing.TraceContext traceCtx = null;
        if (traceCollector != null) {
            traceCtx = traceCollector.startTrace(businessType);
            traceCtx.setInputText(task);
            traceCtx.setConversationUuid(conversationId);
            traceCtx.setTaskUuid(io.lumina.common.core.BaseContext.getTaskUuid());
        }

        try {
            AgentConfig agentConfig = withSystemPrompt(
                    config != null ? config : configLoader.loadConfig(businessType), businessType);

            // 补充 Trace agent 信息
            if (traceCtx != null) {
                traceCtx.setAgentName(agentConfig.getAgentName());
                traceCtx.setAgentType(agentConfig.getAgentType());
                traceCtx.setAgentId(agentConfig.getAgentId());
            }

            // 本轮开始时的会话历史快照（已剔除在途的当前用户消息）
            ConversationHistory history = loadConversationHistory(conversationId, task);
            // 决策型生命周期 Hook：UserPromptSubmit / SessionStart（拒绝经 catch 转 ERROR 流）
            task = applyUserPromptHook(businessType, task, agentConfig, conversationId, true);
            task = applySessionStartHook(businessType, task, agentConfig, conversationId, history);
            task = appendPendingSteering(task, conversationId);

            // 用户消息：净化后的任务文本；提示词模板只走系统提示
            String userPrompt = promptLoader.sanitize(task);

            // 构建上下文消息（含历史记忆 + 长期记忆）
            List<Msg> contextMessages = buildContextMessages(
                    conversationId, history, userPrompt, Collections.emptyList(), agentConfig);

            final io.lumina.agent.tracing.TraceContext finalTraceCtx = traceCtx;
            Flux<StreamChunk> ragSourcesFlux = buildRagSourcesFlux(task, agentConfig, finalTraceCtx);

            // 按 agentType 分发（PlanAndExecute 走组合流，其他走 ReAct）
            Flux<StreamChunk> agentFlux = buildAgentStreamFlux(agentConfig, contextMessages, userPrompt, task,
                    conversationId, null);

            // 注入 TraceContext 到 Reactor Context，供 Tracer 的 callModel/callTool 读取
            Flux<StreamChunk> combined = Flux.concat(ragSourcesFlux, agentFlux);
            if (finalTraceCtx != null) {
                combined = combined.contextWrite(ctx ->
                        ctx.put(io.lumina.agent.tracing.TraceContext.KEY, finalTraceCtx));
                // 装配阶段（上面的 injectTraceContext）从线程上读 Trace；装配完它就只走 Reactor Context 了，
                // 启动线程上的绑定在这里解掉——否则这个线程池线程会一直带着这次执行
                traceCollector.detachFromThread(finalTraceCtx);
            }

            return combined
                    // 带用量的最终分片：总量换成推理链逐步记的和（多轮执行的响应上只有最后一次调用的用量）
                    .map(chunk -> withTraceUsage(chunk, finalTraceCtx))
                    // 订阅即开始执行：这时才落"执行中"的那一行（按步骤刷新进度）——
                    // 没人订阅的流不留一行永远"执行中"
                    .doFirst(() -> {
                        if (finalTraceCtx != null && traceCollector != null) {
                            traceCollector.traceRunning(finalTraceCtx);
                        }
                    })
                    .doOnComplete(() -> {
                        if (finalTraceCtx != null) {
                            finalTraceCtx.markSuccess("流式执行完成");
                        }
                    })
                    .doOnError(err -> {
                        if (finalTraceCtx != null) {
                            finalTraceCtx.markFailed(err.getMessage());
                        }
                    })
                    .doFinally(signal -> {
                        if (finalTraceCtx != null && traceCollector != null) {
                            traceCollector.finishTrace(finalTraceCtx);
                        }
                        BaseContext.clearConversationId();
                        BaseContext.clearSessionMode();
                    });
        } catch (Exception e) {
            log.error("构建流式 Agent 失败: businessType={}", businessType, e);
            if (traceCtx != null && traceCollector != null) {
                traceCtx.markFailed(e.getMessage());
                traceCollector.finishTrace(traceCtx);
            }
            BaseContext.clearConversationId();
            BaseContext.clearSessionMode();
            return Flux.just(new StreamChunk(StreamEventType.ERROR, e.getMessage() != null ? e.getMessage() : "构建 Agent 失败", true));
        }
    }

    /**
     * 流式执行多模态 Agent（支持图片 + 文档）
     *
     * @since 3.3.0
     */
    @Override
    @Observed(name = "agent.execute.multimodalStream", contextualName = "agent-multimodal-stream")
    public Flux<StreamChunk> executeMultimodalStream(String businessType, String task, List<MultimodalContent> contents,
                                                      AgentConfig config, String conversationId) {
        return executeMultimodalStreamInternal(businessType, task, contents, config, conversationId);
    }

    private Flux<StreamChunk> executeMultimodalStreamInternal(String businessType, String task,
                                                               List<MultimodalContent> contents,
                                                               AgentConfig config, String conversationId) {
        int contentCount = contents != null ? contents.size() : 0;
        log.info("开始流式多模态执行 Agent: businessType={}, task={}, contentCount={}, conversationId={}",
                businessType, task, contentCount, conversationId);
        BaseContext.setConversationId(conversationId);
        BaseContext.setSessionMode(effectiveSessionMode(config));
        try {
            AgentConfig agentConfig = withSystemPrompt(
                    config != null ? config : configLoader.loadConfig(businessType), businessType);

            // 本轮开始时的会话历史快照（已剔除在途的当前用户消息）
            ConversationHistory history = loadConversationHistory(conversationId, task);
            // 决策型生命周期 Hook：UserPromptSubmit / SessionStart（拒绝经 catch 转 ERROR 流）
            task = applyUserPromptHook(businessType, task, agentConfig, conversationId, true);
            task = applySessionStartHook(businessType, task, agentConfig, conversationId, history);
            task = appendPendingSteering(task, conversationId);

            // 用户消息：净化后的任务文本；提示词模板只走系统提示
            String userPrompt = promptLoader.sanitize(task);

            List<Msg> contextMessages = buildContextMessages(conversationId, history, userPrompt, contents, agentConfig);

            Flux<StreamChunk> ragSourcesFlux = buildRagSourcesFlux(task, agentConfig, null);

            // 按 agentType 分发（PlanAndExecute 走组合流，其他走 ReAct）
            Flux<StreamChunk> agentFlux = buildAgentStreamFlux(agentConfig, contextMessages, userPrompt, task,
                    conversationId, contents);

            return Flux.concat(ragSourcesFlux, agentFlux)
                    .doFinally(signal -> {
                        BaseContext.clearConversationId();
                        BaseContext.clearSessionMode();
                    });
        } catch (Exception e) {
            log.error("构建流式多模态 Agent 失败: businessType={}", businessType, e);
            BaseContext.clearConversationId();
            BaseContext.clearSessionMode();
            return Flux.just(new StreamChunk(StreamEventType.ERROR,
                    e.getMessage() != null ? e.getMessage() : "构建多模态 Agent 失败", true));
        }
    }

    /**
     * 构建上下文消息（含历史记忆 + 当前多模态输入）
     *
     * <p>多模态内容按类型分发：
     * <ul>
     *   <li>{@link MultimodalImage} → {@code ImageBlock}（Base64 图片）</li>
     *   <li>{@link MultimodalDocument} → {@code TextBlock}（文档提取文本）</li>
     * </ul>
     *
     * <p>列表里可以有 SYSTEM 消息（长期记忆 / 技能目录 / 历史摘要），它们只承载上下文段、参与预算计价；
     * 进入 SDK 前由 {@link ModelInput#of} 折进系统提示——对话消息本身只含当前用户输入，不含提示词模板。
     *
     * @param conversationId 会话 ID（null 则无历史，仅当前输入）
     * @param history        本轮开始时的会话历史快照（已剔除在途的当前用户消息）
     * @param currentPrompt  当前用户消息文本（净化后的任务）
     * @param contents       当前用户输入携带的多模态内容（图片或文档）
     * @param agentConfig    Agent 配置（副本：提示词模板已解析成系统提示）
     * @return AgentScope Msg 列表
     */
    private List<Msg> buildContextMessages(String conversationId, ConversationHistory history, String currentPrompt,
                                           List<MultimodalContent> contents, AgentConfig agentConfig) {
        List<Msg> messages = new ArrayList<>();

        // Reflective Memory: 注入长期记忆（用户关键事实/偏好）
        int longTermCount = 0;
        if (reflectiveMemoryService != null && conversationId != null
                && agentProperties.getMemory().getReflective().isEnabled()) {
            try {
                Long userId = BaseContext.getUserId();
                Long agentId = agentConfig != null ? agentConfig.getAgentId() : null;
                List<String> longTerm = reflectiveMemoryService.getLongTermMemories(userId, agentId);
                if (longTerm != null && !longTerm.isEmpty()) {
                    longTermCount = longTerm.size();
                    String memoryText = "以下是关于用户的长期记忆（供你参考，不要逐条复述）：\n"
                            + String.join("\n", longTerm);
                    messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent(memoryText).build());
                    log.debug("注入长期记忆: userId={}, 条数={}", userId, longTermCount);
                }
            } catch (Exception e) {
                log.debug("长期记忆加载失败（不影响执行）: {}", e.getMessage());
            }
        }

        // Skill 目录渐进披露：只注入目录（名称+截断描述），全文由模型按需 loadSkill
        if (skillCatalogProvider != null && agentProperties.getSkill().isEnabled()) {
            try {
                messages.add(buildSkillCatalogMessage());
            } catch (Exception e) {
                log.debug("技能目录加载失败（不影响执行）: {}", e.getMessage());
            }
        }

        if (conversationId != null) {
            HistorySelection selection = loadHistoryWithinBudget(history.memories(), currentPrompt,
                    contents, agentConfig, messages);
            List<MemoryManager.Memory> retained = selection.selected();
            List<MemoryManager.Memory> dropped = selection.dropped();

            // 上下文压缩（两级）：压缩区域 = 预算裁掉的部分 + 条数阈值触发时更早的保留区消息
            LuminaAgentProperties.CompressionConfig compressionConfig =
                    agentProperties.getMemory().getCompression();
            List<MemoryManager.Memory> toCompress = new ArrayList<>(dropped);
            if (compressionConfig.isEnabled() && retained.size() > compressionConfig.getThreshold()) {
                int splitIndex = retained.size() - compressionConfig.getRecentKeepCount();
                if (splitIndex > 0) {
                    toCompress.addAll(retained.subList(0, splitIndex));
                    retained = new ArrayList<>(retained.subList(splitIndex, retained.size()));
                }
            }

            // 第二级：LLM 检查点摘要（无收益/失败返回 null，降级为直接丢弃，绝不回退全量加载）
            if (!toCompress.isEmpty() && compressionConfig.isEnabled() && contextSummarizer != null) {
                String summary = null;
                try {
                    summary = contextSummarizer.summarizeCheckpoint(toCompress,
                            agentConfig != null ? agentConfig.getPromptTemplate() : null, null);
                } catch (Exception e) {
                    log.warn("上下文压缩失败，降级为预算裁剪: {}", e.getMessage());
                }
                if (summary != null) {
                    messages.add(Msg.builder().role(MsgRole.SYSTEM)
                            .textContent("[对话历史摘要] " + summary).build());
                    log.info("上下文压缩: {} 条旧消息压缩为检查点摘要，保留 {} 条最近消息",
                            toCompress.size(), retained.size());
                } else {
                    log.info("上下文预算裁剪: 摘要不可用，丢弃 {} 条最旧历史", toCompress.size());
                }
            } else if (!toCompress.isEmpty()) {
                log.info("上下文预算裁剪: 丢弃 {} 条最旧历史", toCompress.size());
            }

            for (MemoryManager.Memory m : retained) {
                MsgRole role = "assistant".equals(m.role()) ? MsgRole.ASSISTANT
                        : "system".equals(m.role()) ? MsgRole.SYSTEM : MsgRole.USER;
                messages.add(Msg.builder().role(role).textContent(m.content()).build());
            }
            log.debug("加载历史记忆: conversationId={}, 条数={}", conversationId, retained.size());

            // Trace 埋点：记忆注入（原始历史总量）
            if (traceCollector != null) {
                traceCollector.recordMemoryStep(longTermCount, retained.size() + toCompress.size());
            }
        }

        // 追加当前用户消息
        if (contents == null || contents.isEmpty()) {
            messages.add(Msg.builder().role(MsgRole.USER).textContent(currentPrompt).build());
        } else {
            List<ContentBlock> blocks = new ArrayList<>();
            blocks.add(TextBlock.builder().text(currentPrompt).build());
            for (MultimodalContent content : contents) {
                if (content instanceof MultimodalImage image) {
                    blocks.add(ImageBlock.builder()
                            .source(Base64Source.builder()
                                    .mediaType(image.getMediaType())
                                    .data(image.getData())
                                    .build())
                            .build());
                } else if (content instanceof MultimodalDocument doc) {
                    if (doc.text() != null && !doc.text().isBlank()) {
                        blocks.add(TextBlock.builder()
                                .text("[文档内容: " + (doc.sourceFileName() != null ? doc.sourceFileName() : "未命名") + "]\n"
                                        + doc.text())
                                .build());
                    }
                }
            }
            messages.add(Msg.builder().role(MsgRole.USER).content(blocks).build());
        }
        return messages;
    }

    /** 历史装填结果（预算内保留 + 被裁掉的部分，内容均为确定性修剪后的视图） */
    private record HistorySelection(List<MemoryManager.Memory> selected, List<MemoryManager.Memory> dropped) {
    }

    /** 系统提示为空时的兜底（模板解析后总有正文，正常走不到这里） */
    private static final String DEFAULT_SYSTEM_PROMPT = "You are a helpful AI assistant.";

    private static String systemOrDefault(String systemPrompt) {
        return systemPrompt != null && !systemPrompt.isBlank() ? systemPrompt : DEFAULT_SYSTEM_PROMPT;
    }

    /**
     * 本轮开始时的会话历史快照
     *
     * @param memories  历史记忆（时间升序，已剔除在途的当前用户消息）
     * @param firstTurn 没有历史——SessionStart 钩子按它判断首轮
     */
    private record ConversationHistory(List<MemoryManager.Memory> memories, boolean firstTurn) {

        static final ConversationHistory NONE = new ConversationHistory(List.of(), true);
    }

    /**
     * 读取会话历史，并剔除"在途"的当前用户消息
     *
     * <p>带会话的执行，Service 层在调用引擎前已把本轮用户消息落库（中断的回合也留得下用户这一句）。
     * Redis 里没有这个会话的记忆时（新会话首轮、过期、换实例）会从 DB 冷启回填，本轮这句也被带回 Redis——
     * 不剔除的话它会作为"历史"进入本轮的模型输入，回合结束时引擎再记一次，之后每一轮的历史里都有两句。
     * 判定：末尾是一条孤立的用户消息，且与本轮入参相同。剔除后由引擎在本轮末尾记入规范的那一份。
     * 读不到历史不影响回合（按没有历史处理）。
     */
    private ConversationHistory loadConversationHistory(String conversationId, String inputTask) {
        if (conversationId == null) {
            return ConversationHistory.NONE;
        }
        List<MemoryManager.Memory> memories;
        try {
            memories = memoryManager.getMemories(conversationId);
        } catch (Exception e) {
            log.warn("读取会话历史失败（本轮不带历史）: conversationId={}, error={}", conversationId, e.getMessage());
            return ConversationHistory.NONE;
        }
        if (memories == null || memories.isEmpty()) {
            return ConversationHistory.NONE;
        }
        // 内存模式下拿到的是存储里的同一个列表：先留快照，再动存储
        List<MemoryManager.Memory> snapshot = new ArrayList<>(memories);
        MemoryManager.Memory last = snapshot.get(snapshot.size() - 1);
        if (!isInFlightUserMessage(last, inputTask)) {
            return new ConversationHistory(snapshot, false);
        }
        memoryManager.removeLastMemory(conversationId, last);
        List<MemoryManager.Memory> rest = new ArrayList<>(snapshot.subList(0, snapshot.size() - 1));
        log.info("剔除在途的当前用户消息: conversationId={}, 剩余历史 {} 条", conversationId, rest.size());
        return new ConversationHistory(rest, rest.isEmpty());
    }

    /** 末尾这条是不是本轮自己的用户消息（执行前已落库、被冷启回填带回的那一份） */
    private static boolean isInFlightUserMessage(MemoryManager.Memory last, String inputTask) {
        return "user".equals(last.role()) && inputTask != null && !inputTask.isEmpty()
                && inputTask.equals(last.content());
    }

    /**
     * 提示词模板解析成系统提示，写进配置副本
     *
     * <p>引擎内一律读副本：下游（ReAct 系统提示 / Plan 系统提示 / MultiAgent Supervisor / 历史预算）拿到的是
     * 同一份已解析的系统提示；ConfigLoader 缓存的共享实例与调用方传入的配置保持原样。
     */
    private AgentConfig withSystemPrompt(AgentConfig source, String businessType) {
        AgentConfig effective = new AgentConfig();
        BeanUtils.copyProperties(source, effective);
        effective.setPromptTemplate(promptLoader.resolveSystemPrompt(source.getPromptTemplate(), businessType));
        return effective;
    }

    /**
     * 构建技能目录消息（渐进披露第一段：仅目录，不含全文）
     *
     * <p>注入位置在历史消息之前，目录成本自然计入 Token 预算。
     *
     * @since 3.11.0
     */
    private Msg buildSkillCatalogMessage() {
        LuminaAgentProperties.SkillConfig skillConfig = agentProperties.getSkill();
        List<io.lumina.agent.service.SkillCatalogProvider.SkillCatalogEntry> entries =
                skillCatalogProvider.listSkills();
        int limit = Math.min(entries.size(), skillConfig.getMaxCatalogEntries());
        if (limit == 0) {
            return Msg.builder().role(MsgRole.SYSTEM)
                    .textContent("<available_skills>（当前无可用技能）</available_skills>").build();
        }
        StringBuilder sb = new StringBuilder("<available_skills>\n");
        sb.append("以下技能可用。判断需要某个技能的完整说明时，调用 util.loadSkill 工具按名加载：\n");
        for (int i = 0; i < limit; i++) {
            io.lumina.agent.service.SkillCatalogProvider.SkillCatalogEntry e = entries.get(i);
            String desc = e.description() != null ? e.description() : "";
            if (desc.length() > skillConfig.getDescriptionMaxLength()) {
                desc = desc.substring(0, skillConfig.getDescriptionMaxLength()) + "...";
            }
            sb.append("- ").append(e.name()).append(": ").append(desc);
            if (e.whenToUse() != null && !e.whenToUse().isBlank()) {
                sb.append("（适用: ").append(e.whenToUse()).append("）");
            }
            sb.append("\n");
        }
        sb.append("</available_skills>");
        return Msg.builder().role(MsgRole.SYSTEM).textContent(sb.toString()).build();
    }

    /**
     * 按 Token 预算加载历史消息（从最新向最旧装填，装不下即停）
     *
     * <p>两级压缩的第一级（确定性修剪）在此应用：超过 pruneThresholdChars 的消息
     * 先做 head/tail 修剪视图，再参与预算计价。
     * 预算 = contextWindowTokens - [系统提示词 + 已注入的长期记忆 + 当前输入（含多模态）] 的估算成本。
     * 预算关闭（contextWindowTokens <= 0）时退回固定条数窗口（historyWindowSize）。
     *
     * @param memories       本轮开始时的会话历史快照（时间升序，已剔除在途的当前用户消息）
     * @param currentPrompt  当前用户消息文本
     * @param contents       当前输入的多模态内容（图片按固定成本、文档按文本估算）
     * @param agentConfig    Agent 配置（取系统提示词）
     * @param assembled      已组装的消息（含长期记忆 SYSTEM 消息）
     * @return 装填结果（selected 时间升序；dropped 为未装进预算的更旧消息，时间升序）
     * @since 3.11.0
     */
    private HistorySelection loadHistoryWithinBudget(List<MemoryManager.Memory> memories, String currentPrompt,
                                                      List<MultimodalContent> contents,
                                                      AgentConfig agentConfig, List<Msg> assembled) {
        LuminaAgentProperties.MemoryConfig memoryConfig = agentProperties.getMemory();
        int windowTokens = memoryConfig.getContextWindowTokens();
        if (windowTokens <= 0) {
            List<MemoryManager.Memory> recent = tail(memories, memoryConfig.getHistoryWindowSize());
            return new HistorySelection(pruneHistoryView(recent), List.of());
        }

        List<MemoryManager.Memory> recent = pruneHistoryView(tail(memories, memoryConfig.getMaxHistoryMessages()));

        int spent = TokenEstimator.estimateTokens(currentPrompt)
                + TokenEstimator.estimateTokens(agentConfig != null ? agentConfig.getPromptTemplate() : null)
                + estimateMultimodalTokenCost(contents);
        for (Msg m : assembled) {
            spent += TokenEstimator.estimateTokens(m.getTextContent());
        }
        int budget = windowTokens - spent;

        // 从最新到最旧装填，装不下即停（宁可少带历史，绝不超窗）
        List<String> newestFirst = new ArrayList<>(recent.size());
        for (int i = recent.size() - 1; i >= 0; i--) {
            newestFirst.add(recent.get(i).content());
        }
        int keep = TokenEstimator.countWithinBudget(newestFirst, budget);
        if (keep < recent.size()) {
            log.info("上下文预算裁剪: budget={} tokens, 历史 {} 条 -> 保留最近 {} 条",
                    budget, recent.size(), keep);
        }
        return new HistorySelection(
                new ArrayList<>(recent.subList(recent.size() - keep, recent.size())),
                new ArrayList<>(recent.subList(0, recent.size() - keep)));
    }

    /** 历史快照的最后 n 条（与 {@link MemoryManager#getRecentMemories} 同语义） */
    private static List<MemoryManager.Memory> tail(List<MemoryManager.Memory> memories, int n) {
        if (memories.isEmpty() || memories.size() <= n) {
            return memories;
        }
        return new ArrayList<>(memories.subList(memories.size() - n, memories.size()));
    }

    /**
     * 对历史消息应用确定性修剪视图（第一级压缩，免 LLM）
     */
    private List<MemoryManager.Memory> pruneHistoryView(List<MemoryManager.Memory> memories) {
        LuminaAgentProperties.CompressionConfig cc = agentProperties.getMemory().getCompression();
        if (!cc.isPruneEnabled() || memories.isEmpty()) {
            return memories;
        }
        List<MemoryManager.Memory> pruned = new ArrayList<>(memories.size());
        for (MemoryManager.Memory m : memories) {
            String content = ContextPruner.prune(m.content(), cc.getPruneThresholdChars(),
                    cc.getPruneHeadChars(), cc.getPruneTailChars());
            pruned.add(content == m.content() ? m
                    : new MemoryManager.Memory(m.role(), content, m.timestamp()));
        }
        return pruned;
    }

    /**
     * 估算多模态内容的 token 成本（图片按尺寸感知估算，文档按提取文本估算）
     */
    private int estimateMultimodalTokenCost(List<MultimodalContent> contents) {
        if (contents == null || contents.isEmpty()) {
            return 0;
        }
        int cost = 0;
        for (MultimodalContent content : contents) {
            if (content instanceof MultimodalImage image) {
                cost += TokenEstimator.estimateImageTokens(image.getData());
            } else if (content instanceof MultimodalDocument doc) {
                cost += TokenEstimator.estimateTokens(doc.text());
            }
        }
        return cost;
    }

    /**
     * AgentScope 细粒度事件 → AgentEvent → 旧协议 StreamChunk（单一翻译点，AG-UI 通道共享同一翻译）
     *
     * <p>翻译器有状态（累积工具结果、生成消息 ID），每次订阅各用一个实例。
     */
    private Flux<StreamChunk> projectChunks(Flux<io.agentscope.core.event.AgentEvent> events) {
        return Flux.defer(() -> {
            AgentEventTranslator translator = new AgentEventTranslator();
            return events.concatMapIterable(translator::translate).mapNotNull(StreamChunkProjector::project);
        });
    }

    /** 上下文溢出的错误签名（跨 provider 的小集合，宁可漏判也不误重试无关错误） */
    private static final String[] OVERFLOW_SIGNATURES = {
            "context length", "context window", "maximum context", "context_length_exceeded",
            "prompt is too long", "messages too long", "too long for this model",
            "exceeds the context", "input too large"
    };

    /**
     * 交给模型的一次输入：系统提示与对话消息分离
     *
     * <p>系统提示只走 {@code sysPrompt}：已解析的模板 + 引擎用 SYSTEM 消息承载的上下文段（长期记忆 /
     * 技能目录 / 历史摘要 / 紧急压缩段）。SDK 的 ReActAgent 不接受 {@code call()} / {@code streamEvents()}
     * 入参里的 SYSTEM 消息（2.0.0 起直接抛 IllegalStateException），对话消息里只留 USER / ASSISTANT / TOOL。
     */
    private record ModelInput(String systemPrompt, List<Msg> conversation) {

        static ModelInput of(AgentConfig config, List<Msg> messages) {
            StringBuilder system = new StringBuilder(
                    config.getPromptTemplate() != null ? config.getPromptTemplate() : DEFAULT_SYSTEM_PROMPT);
            List<Msg> conversation = new ArrayList<>(messages.size());
            for (Msg message : messages) {
                if (!MsgRole.SYSTEM.equals(message.getRole())) {
                    conversation.add(message);
                    continue;
                }
                String section = message.getTextContent();
                if (section != null && !section.isBlank()) {
                    system.append("\n\n").append(section);
                }
            }
            return new ModelInput(system.toString(), conversation);
        }
    }

    /**
     * 执行 Agent，上下文溢出时紧急压缩后重试（最多 maxOverflowRetries 次）
     *
     * <p>溢出恢复：provider 报上下文超限后不直接失败，而是确定性紧急压缩
     * （免 LLM，毫秒级）再重试——"已落地的削减就是重试凭证"。
     *
     * @since 3.11.0
     */
    Msg executeWithOverflowRecovery(AgentConfig config, List<Msg> messages) {
        int retries = Math.max(0, agentProperties.getMemory().getCompression().getMaxOverflowRetries());
        List<Msg> current = messages;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                return executeAgentWithAgentScope(config, current);
            } catch (Exception e) {
                if (attempt == retries || !isContextOverflow(e) || current.size() <= 3) {
                    throw e;
                }
                log.warn("上下文溢出（{}），紧急压缩后重试", e.getMessage());
                current = emergencyCompact(current);
            }
        }
        // 循环必然 return 或 throw，此处不可达
        throw new IllegalStateException("unreachable");
    }

    /**
     * 判断异常链中是否为上下文溢出错误
     */
    private boolean isContextOverflow(Throwable e) {
        Throwable t = e;
        while (t != null) {
            String msg = t.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(java.util.Locale.ROOT);
                for (String signature : OVERFLOW_SIGNATURES) {
                    if (lower.contains(signature)) {
                        return true;
                    }
                }
            }
            t = t.getCause();
        }
        return false;
    }

    /**
     * 溢出紧急压缩：保留头部 SYSTEM 消息（长期记忆/历史摘要）+ 最近 2 条消息，
     * 中段用确定性修剪压成一条 SYSTEM 摘要段（不调 LLM）
     *
     * @since 3.11.0
     */
    private List<Msg> emergencyCompact(List<Msg> messages) {
        List<Msg> compacted = new ArrayList<>();
        int firstNonSystem = 0;
        while (firstNonSystem < messages.size()
                && MsgRole.SYSTEM.equals(messages.get(firstNonSystem).getRole())) {
            firstNonSystem++;
        }
        int tailKeep = Math.max(0, Math.min(2, messages.size() - firstNonSystem));
        compacted.addAll(messages.subList(0, firstNonSystem));

        int midEnd = messages.size() - tailKeep;
        if (midEnd > firstNonSystem) {
            StringBuilder mid = new StringBuilder("[早期对话已紧急压缩]\n");
            for (int i = firstNonSystem; i < midEnd; i++) {
                Msg m = messages.get(i);
                String role = m.getRole() != null ? m.getRole().name() : "UNKNOWN";
                String text = m.getTextContent();
                if (text != null && !text.isBlank()) {
                    mid.append(role).append(": ")
                            .append(ContextPruner.prune(text, 200, 100, 50)).append("\n");
                }
            }
            compacted.add(Msg.builder().role(MsgRole.SYSTEM).textContent(mid.toString()).build());
        }
        compacted.addAll(messages.subList(messages.size() - tailKeep, messages.size()));
        log.info("溢出紧急压缩: {} 条消息 -> {} 条", messages.size(), compacted.size());
        return compacted;
    }

    /**
     * 使用 AgentScope 执行 Agent
     *
     * <p>集成 AgentScope Java SDK 实现 ReAct Agent 执行。
     *
     * @return AgentScope 响应 Msg
     * @throws RuntimeException 当 LLM 返回空响应或熔断器开启时抛出
     */
    private Msg executeAgentWithAgentScope(AgentConfig config, List<Msg> messages) {
        log.info("Agent 配置: name={}, type={}", config.getAgentName(), config.getAgentType());
        log.info("Agent 上下文消息数: {}", messages.size());

        try {
            // 按 agentType 从注册表取执行器（与流式路径同一张表）；没有登记的类型走默认的 ReAct
            Msg response = agentTypes.resolve(config.getAgentType()).execute(config, messages, agentRuntime);

            if (response != null) {
                return response;
            } else {
                log.error("Agent 返回空响应，LLM 可能未正确配置");
                throw new BusinessException(ErrorCode.AGENT_EXECUTE_FAILED, "LLM 返回空响应，请检查 API Key 和模型配置");
            }

        } catch (Exception e) {
            if (llmResilience.isCircuitBreakerOpen()) {
                log.error("LLM 熔断器已开启: {}", e.getMessage());
                throw new BusinessException(ErrorCode.AGENT_EXECUTE_FAILED, "LLM 服务暂时不可用（熔断器开启），请稍后重试", e);
            }
            log.error("AgentScope 执行失败: {}", e.getMessage(), e);
            throw new BusinessException(ErrorCode.AGENT_EXECUTE_FAILED, "Agent 执行失败: " + e.getMessage(), e);
        }
    }

    /**
     * 注入 TraceContext 到 Reactor Context（供 Tracer 的 callModel/callTool 读取）
     *
     * <p>所有 agent.call() 路径统一调用此方法包裹 Mono，确保 TraceContext 可达。
     *
     * @param mono 原始 Mono
     * @return 注入了 TraceContext 的 Mono（无 TraceContext 时原样返回）
     */
    private Mono<Msg> injectTraceContext(Mono<Msg> mono) {
        io.lumina.agent.tracing.TraceContext tCtx =
                traceCollector != null ? traceCollector.getCurrentContext() : null;
        if (tCtx != null) {
            return mono.contextWrite(ctx ->
                    ctx.put(io.lumina.agent.tracing.TraceContext.KEY, tCtx));
        }
        return mono;
    }

    /**
     * 使用 Failover 链执行 ReAct Agent
     *
     * <p>主 Provider 失败时按 fallbackProviders 顺序尝试，每个 Provider 独立构建 Model + Agent。
     *
     * @since 3.3.1
     */
    private Msg executeWithFailoverChain(AgentConfig config, List<Msg> messages,
                                         List<AgentConfig.FallbackProvider> fallbacks) {
        List<java.util.function.Supplier<Msg>> chain = new java.util.ArrayList<>();
        List<String> names = new java.util.ArrayList<>();

        // 系统提示与对话消息在这里拆一次，链上每个 Provider 用同一份
        ModelInput input = ModelInput.of(config, messages);

        // 主 Provider
        AgentConfig.LLMConfig primaryConfig = resolveLlmConfig(config);
        chain.add(() -> llmResilience.execute("agent-call",
                () -> injectTraceContext(createReActAgent(config, primaryConfig, input.systemPrompt())
                        .call(input.conversation())).block()));
        names.add(primaryConfig.getModelType() + "/" + primaryConfig.getModelName());

        // Fallback Providers：与主 Provider 同一套 Agent 构建（迭代上限 / 结构化输出 / RAG），只换模型
        for (AgentConfig.FallbackProvider fp : fallbacks) {
            AgentConfig.LLMConfig fbConfig = fallbackLlmConfig(primaryConfig, fp);
            chain.add(() -> {
                log.info("Failover 尝试: {}/{}", fbConfig.getModelType(), fbConfig.getModelName());
                return injectTraceContext(createReActAgent(config, fbConfig, input.systemPrompt())
                        .call(input.conversation())).block();
            });
            names.add(fbConfig.getModelType() + "/" + fbConfig.getModelName());
        }

        log.info("启用 Provider Failover 链: {} 个 Provider", chain.size());
        return ProviderFailover.executeWithFailover(chain, names);
    }

    /** 备选 Provider 的模型配置：模型 / 协议 / Key / 地址取它自己的，生成参数继承主配置；Key 留空 = 沿用全局 Key */
    private static AgentConfig.LLMConfig fallbackLlmConfig(AgentConfig.LLMConfig primary,
                                                            AgentConfig.FallbackProvider fp) {
        AgentConfig.LLMConfig fbConfig = new AgentConfig.LLMConfig();
        fbConfig.setModelType(fp.getModelType());
        fbConfig.setModelName(fp.getModelName());
        fbConfig.setApiKey(fp.getApiKey());
        fbConfig.setBaseUrl(fp.getBaseUrl());
        fbConfig.setTemperature(primary.getTemperature());
        fbConfig.setMaxTokens(primary.getMaxTokens());
        fbConfig.setTopP(primary.getTopP());
        fbConfig.setFrequencyPenalty(primary.getFrequencyPenalty());
        fbConfig.setPresencePenalty(primary.getPresencePenalty());
        return fbConfig;
    }

    /**
     * ReAct 流式：订阅 AgentScope 细粒度事件流（正文 / 思考 / 工具调用 / 工具结果各自独立成事件），
     * 上下文溢出时紧急压缩后重试一次。模型配置由调用方给——主备链上每个 Provider 各走一遍
     */
    private Flux<StreamChunk> reActStream(AgentConfig config, AgentConfig.LLMConfig llmConfig, List<Msg> messages) {
        boolean overflowRetryEnabled = agentProperties.getMemory().getCompression()
                .getMaxOverflowRetries() > 0;
        ModelInput input = ModelInput.of(config, messages);
        ReActAgent agent = createReActAgent(config, llmConfig, input.systemPrompt());
        return projectChunks(agent.streamEvents(input.conversation()))
                .onErrorResume(e -> {
                    if (overflowRetryEnabled && isContextOverflow(e) && messages.size() > 3) {
                        log.warn("流式上下文溢出（{}），紧急压缩后重试", e.getMessage());
                        // 压缩产生的 SYSTEM 摘要段同样折进系统提示
                        ModelInput retryInput = ModelInput.of(config, emergencyCompact(messages));
                        ReActAgent retryAgent = createReActAgent(config, llmConfig, retryInput.systemPrompt());
                        return projectChunks(retryAgent.streamEvents(retryInput.conversation()));
                    }
                    return Flux.error(e);
                });
    }

    /**
     * 主备切换的流式版：与同步的 {@link #executeWithFailoverChain} 同一条链、同一个切换条件
     * （见 {@link ProviderFailover#streamWithFailover}）
     */
    private Flux<StreamChunk> streamWithFailoverChain(AgentConfig config, List<Msg> messages,
                                                      List<AgentConfig.FallbackProvider> fallbacks) {
        AgentConfig.LLMConfig primaryConfig = resolveLlmConfig(config);
        List<java.util.function.Supplier<Flux<StreamChunk>>> chain = new ArrayList<>();
        List<String> names = new ArrayList<>();
        chain.add(() -> reActStream(config, primaryConfig, messages));
        names.add(primaryConfig.getModelType() + "/" + primaryConfig.getModelName());
        for (AgentConfig.FallbackProvider fp : fallbacks) {
            AgentConfig.LLMConfig fbConfig = fallbackLlmConfig(primaryConfig, fp);
            chain.add(() -> {
                log.info("流式 Failover 尝试: {}/{}", fbConfig.getModelType(), fbConfig.getModelName());
                return reActStream(config, fbConfig, messages);
            });
            names.add(fbConfig.getModelType() + "/" + fbConfig.getModelName());
        }
        log.info("启用 Provider Failover 链（流式）: {} 个 Provider", chain.size());
        return ProviderFailover.streamWithFailover(chain, names);
    }

    /**
     * 从 LLMConfig 构建 Model（带缓存）
     */
    private Model buildModelFromConfig(AgentConfig.LLMConfig llmConfig) {
        String modelKey = buildModelCacheKey(llmConfig);
        return modelCache.get(modelKey, k -> {
            String resolvedApiKey = (llmConfig.getApiKey() != null && !llmConfig.getApiKey().isEmpty())
                    ? llmConfig.getApiKey() : getApiKey();
            return chatModelFactory.create(llmConfig, agentProperties.getLlm(), resolvedApiKey);
        });
    }

    /**
     * Plan-Execute 模式执行
     *
     * <p>用 Planner（无工具）分解任务 → Executor（带工具）逐步执行 → Summarizer 汇总。
     *
     * @since 3.3.0
     */
    private Msg executePlanAndExecute(AgentConfig config, List<Msg> messages) {
        // 系统提示（模板 + 上下文段）与对话消息分离：Planner / Executor / Summarizer 都从这份输入取
        ModelInput input = ModelInput.of(config, messages);
        // 提取最后一条用户消息作为执行任务
        String userPrompt = lastUserText(input.conversation());
        // 历史上下文按 Token 预算装填（替代固定 6 条 x 500 字符）
        String conversationContext = buildPlanConversationContext(input.conversation());

        AgentConfig.LLMConfig llmConfig = resolveLlmConfig(config);
        String modelKey = buildModelCacheKey(llmConfig);
        Model model = modelCache.get(modelKey, k -> {
            String resolvedApiKey = (llmConfig.getApiKey() != null && !llmConfig.getApiKey().isEmpty())
                    ? llmConfig.getApiKey() : getApiKey();
            return chatModelFactory.create(llmConfig, agentProperties.getLlm(), resolvedApiKey);
        });
        Toolkit toolkit = resolveToolkit(config);

        PlanExecuteAgent peAgent = new PlanExecuteAgent(model, toolkit, userPrompt,
                input.systemPrompt() + "\n\n" + conversationContext);
        peAgent.setTraceCollector(traceCollector);

        return llmResilience.execute("agent-call", () -> peAgent.execute());
    }

    /** 最后一条用户消息的文本（没有则取末尾消息） */
    private static String lastUserText(List<Msg> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (MsgRole.USER.equals(msg.getRole())) {
                return msg.getTextContent() != null ? msg.getTextContent() : "";
            }
        }
        return messages.isEmpty() ? "" : messages.get(messages.size() - 1).getTextContent();
    }

    /**
     * 构建 Plan-Execute 路径的对话上下文摘要（按 Token 预算从最新向最旧装填）
     *
     * <p>Plan 路径的上下文作为系统提示词附加段，只占输入预算的 1/4；
     * 预算关闭时给固定 2000 token。单条消息超过 2000 字符时截断。
     *
     * @since 3.11.0
     */
    private String buildPlanConversationContext(List<Msg> messages) {
        int windowTokens = agentProperties.getMemory().getContextWindowTokens();
        int budget = windowTokens > 0 ? Math.max(windowTokens / 4, 500) : 2000;

        List<String> newestFirst = new ArrayList<>(messages.size());
        for (Msg msg : messages) {
            String text = msg.getTextContent();
            newestFirst.add(text != null ? text : "");
        }
        int keep = TokenEstimator.countWithinBudget(newestFirst, budget);

        StringBuilder ctx = new StringBuilder();
        for (int i = messages.size() - keep; i < messages.size(); i++) {
            Msg msg = messages.get(i);
            String role = msg.getRole() != null ? msg.getRole().name() : "UNKNOWN";
            String text = msg.getTextContent();
            if (text != null && !text.isBlank()) {
                ctx.append(role).append(": ").append(text, 0, Math.min(2000, text.length())).append("\n");
            }
        }
        return ctx.toString();
    }

    /**
     * MultiAgent 模式执行——Supervisor 路由 + 专家协作
     *
     * <p>Supervisor LLM 接收用户请求，判断交给哪个专家 Agent 处理，
     * 专家结果回传后 Supervisor 决定是否继续路由或汇总回复。
     *
     * @since 3.8.0
     */
    private Msg executeMultiAgent(AgentConfig config, List<Msg> messages) {
        List<AgentConfig.SubAgentConfig> subAgentConfigs = config.getSubAgents();
        if (subAgentConfigs == null || subAgentConfigs.isEmpty()) {
            log.warn("MultiAgent 未配置子 Agent，降级为 ReAct 模式");
            ModelInput fallback = ModelInput.of(config, messages);
            ReActAgent agent = createReActAgent(config, fallback.systemPrompt());
            return injectTraceContext(agent.call(fallback.conversation())).block();
        }

        // 系统提示（模板 + 上下文段）交给 Supervisor，对话消息不含 SYSTEM
        ModelInput input = ModelInput.of(config, messages);

        // 解析 Supervisor 的 Model
        AgentConfig.LLMConfig supervisorLlmConfig = resolveLlmConfig(config);
        String supervisorModelKey = buildModelCacheKey(supervisorLlmConfig);
        Model supervisorModel = modelCache.get(supervisorModelKey, k -> {
            String resolvedApiKey = (supervisorLlmConfig.getApiKey() != null && !supervisorLlmConfig.getApiKey().isEmpty())
                    ? supervisorLlmConfig.getApiKey() : getApiKey();
            return chatModelFactory.create(supervisorLlmConfig, agentProperties.getLlm(), resolvedApiKey);
        });

        // 解析每个子 Agent 的 Model + Toolkit
        List<io.lumina.agent.engine.MultiAgentSupervisor.SubAgentSpec> specs = new ArrayList<>();
        for (AgentConfig.SubAgentConfig subCfg : subAgentConfigs) {
            // 子 Agent 的 LLM 配置：有则用自己的，无则继承父 Agent 的
            AgentConfig.LLMConfig subLlm = subCfg.getLlmConfig() != null
                    ? subCfg.getLlmConfig() : supervisorLlmConfig;
            String subModelKey = buildModelCacheKey(subLlm);
            Model subModel = modelCache.get(subModelKey, k -> {
                String resolvedApiKey = (subLlm.getApiKey() != null && !subLlm.getApiKey().isEmpty())
                        ? subLlm.getApiKey() : getApiKey();
                return chatModelFactory.create(subLlm, agentProperties.getLlm(), resolvedApiKey);
            });

            // 子 Agent 的 Toolkit：有则用自己的，无则继承父 Agent 的
            // 权限冻结：委派只能收紧不能扩大——子工具白名单收敛为父白名单的子集
            Toolkit subToolkit;
            if (subCfg.getToolConfig() != null) {
                AgentConfig.ToolConfig subToolConfig = subCfg.getToolConfig();
                List<String> parentTools = config.getToolConfig() != null
                        ? config.getToolConfig().getTools() : null;
                if (parentTools != null && !parentTools.isEmpty()) {
                    List<String> requested = subToolConfig.getTools() != null
                            ? new ArrayList<>(subToolConfig.getTools()) : new ArrayList<>();
                    // 子配置声明"全部工具"或未列工具时，按父白名单执行（不允许扩大）
                    if (Boolean.TRUE.equals(subToolConfig.getEnableAll()) || requested.isEmpty()) {
                        requested = new ArrayList<>(parentTools);
                    } else {
                        requested.retainAll(parentTools);
                    }
                    if (requested.isEmpty()) {
                        // 交集为空 → 冻结为空工具集（注意：不能走 resolveToolkit，
                        // 空白名单的既有语义是注册全部工具）
                        log.warn("子 Agent {} 工具白名单与父白名单交集为空，委派工具集冻结为空集",
                                subCfg.getName());
                        subToolkit = new Toolkit();
                        specs.add(new io.lumina.agent.engine.MultiAgentSupervisor.SubAgentSpec(
                                subCfg.getName(), subCfg.getDescription(),
                                resolveSubAgentPrompt(subCfg, config), subModel, subToolkit));
                        continue;
                    }
                    AgentConfig.ToolConfig frozen = new AgentConfig.ToolConfig();
                    frozen.setTools(requested);
                    frozen.setEnableAll(false);
                    subToolConfig = frozen;
                    log.info("子 Agent {} 委派权限冻结: 工具集收敛为与父白名单交集（{} 个）",
                            subCfg.getName(), requested.size());
                }
                AgentConfig toolConfig = new AgentConfig();
                toolConfig.setToolConfig(subToolConfig);
                toolConfig.setAgentId(null);
                subToolkit = buildToolkit(toolConfig);
            } else {
                subToolkit = resolveToolkit(config);
            }

            String subSysPrompt = resolveSubAgentPrompt(subCfg, config);

            specs.add(new io.lumina.agent.engine.MultiAgentSupervisor.SubAgentSpec(
                    subCfg.getName(), subCfg.getDescription(), subSysPrompt, subModel, subToolkit));
        }

        log.info("MultiAgent 配置: {} 个专家", specs.size());

        io.lumina.agent.engine.MultiAgentSupervisor supervisor =
                new io.lumina.agent.engine.MultiAgentSupervisor(
                        supervisorModel, specs, input.systemPrompt(),
                        config.getMaxIterations() != null ? config.getMaxIterations() : 5);
        supervisor.setTraceCollector(traceCollector);

        return llmResilience.execute("agent-call", () -> supervisor.execute(input.conversation()));
    }

    /**
     * 子 Agent 的系统提示：自带提示词同样只当系统提示（去掉末尾的任务占位行），没有则继承父 Agent 的
     */
    private String resolveSubAgentPrompt(AgentConfig.SubAgentConfig subCfg, AgentConfig config) {
        String resolved = promptLoader.toSystemPrompt(subCfg.getSysPrompt());
        return resolved != null ? resolved : config.getPromptTemplate();
    }

    /**
     * 构建 Agent 流式输出 Flux（按 agentType 分发：PlanAndExecute 走 PlanExecuteAgent，其他走 ReAct）
     *
     * <p>统一应用流式选项、回复累积、记忆保存、错误降级。
     *
     * @param agentConfig     Agent 配置
     * @param contextMessages 上下文消息（ReAct 路径使用）
     * @param userPrompt      用户原始 prompt（Plan-Execute 路径使用，用于提取任务）
     * @param task            任务文本（用于记忆保存）
     * @param conversationId  会话 ID
     * @return StreamChunk 流
     * @since 3.3.1
     */
    private Flux<StreamChunk> buildAgentStreamFlux(AgentConfig agentConfig, List<Msg> contextMessages,
                                                    String userPrompt, String task, String conversationId,
                                                    List<MultimodalContent> contents) {
        StringBuilder finalResponse = new StringBuilder();
        // 图片历史卸载：记忆落点只留引用标记（一次构建，三种流式终态共用）
        String imageNote = MultimodalImage.buildReferenceNote(contents);

        String agentType = agentConfig.getAgentType();
        // 按 agentType 从注册表取执行器（与同步路径同一张表）；没有登记的类型走默认的 ReAct
        AgentTypeHandler handler = agentTypes.resolve(agentType);
        // 段构造器：消息列表 → 单段流（ReAct 含溢出重试 / PlanAndExecute 组合流 / 其余类型整段回复），
        // 为 Stop 钩子继续执行提供可重入的段工厂
        java.util.function.Function<List<Msg>, Flux<StreamChunk>> segmentBuilder =
                msgs -> handler.stream(agentConfig, msgs, userPrompt, agentRuntime);

        // 续跑段循环（v3.14 批次 3.1 Stop continue + 3.2 转向消息共享预算）：
        // 段完成后优先消费转向、其次咨询 Stop 钩子，CONTINUE 则并入产出与指令再跑一段；
        // 两者都未启用时退化为单段（与既有行为完全一致）
        boolean hooksActive = hookInvoker != null && hookInvoker.isEnabled();
        boolean steeringActive = isSteeringEnabled() && conversationId != null;
        int segmentBudget = segmentContinuesBudget(hooksActive);
        boolean loopActive = segmentBudget > 0
                && ((hooksActive && agentProperties.getHooks().getMaxStopContinues() > 0)
                        || (steeringActive && agentProperties.getSteering().getMaxSegmentContinues() > 0));
        Flux<StreamChunk> agentFlux = loopActive
                ? stopAwareSegmentStream(segmentBuilder, contextMessages, finalResponse,
                        new java.util.concurrent.atomic.AtomicInteger(), segmentBudget,
                        hooksActive, steeringActive, agentConfig, conversationId)
                : segmentBuilder.apply(contextMessages);

        return agentFlux
                .doOnNext(chunk -> {
                    if (StreamEventType.FINAL.equals(chunk.type())
                            || StreamEventType.AGENT_RESULT.equals(chunk.type())) {
                        finalResponse.append(chunk.content());
                    }
                })
                .doOnComplete(() -> {
                    saveStreamMemory(conversationId, task + imageNote, finalResponse.toString(), false);
                    publishTurn(io.lumina.agent.event.AgentTurnEvent.completed(
                            agentConfig.getAgentType(), agentConfig.getAgentId(),
                            agentConfig.getAgentName(), conversationId, true, 0, null));
                })
                .doOnCancel(() -> {
                    saveStreamMemory(conversationId, task + imageNote, finalResponse.toString(), true);
                    publishTurn(io.lumina.agent.event.AgentTurnEvent.interrupted(
                            agentConfig.getAgentType(), agentConfig.getAgentId(),
                            agentConfig.getAgentName(), conversationId, true, "客户端断开，流式取消"));
                })
                .onErrorResume(e -> {
                    log.error("流式执行失败: agentType={}", agentType, e);
                    saveStreamMemory(conversationId, task + imageNote, finalResponse.toString(), true);
                    publishTurn(io.lumina.agent.event.AgentTurnEvent.failed(
                            agentConfig.getAgentType(), agentConfig.getAgentId(),
                            agentConfig.getAgentName(), conversationId, true, 0, e.getMessage()));
                    return Flux.just(new StreamChunk(StreamEventType.ERROR,
                            e.getMessage() != null ? e.getMessage() : "流式执行失败", true));
                });
    }

    /**
     * 流式结束后保存对话记忆（合成闭合：中断/错误时追加标记，保证记忆与落库一致）
     *
     * <p>客户端断开（cancel）、执行错误（error）、正常完成（complete）三种终态都会闭合记忆，
     * 已生成的部分内容不丢弃，避免留下"用户已问、模型无答"的孤儿记录。
     *
     * @since 3.11.0
     */
    private void saveStreamMemory(String conversationId, String task, String response, boolean interrupted) {
        if (conversationId == null || response.isEmpty()) {
            return;
        }
        try {
            memoryManager.addMemory(conversationId, "user", spillHistory("user", conversationId, task));
            memoryManager.addMemory(conversationId, "assistant",
                    spillHistory("assistant", conversationId,
                            interrupted ? response + INTERRUPTED_RESPONSE_MARKER : response));
        } catch (Exception e) {
            log.warn("保存流式记忆失败（不影响主流程）: conversationId={}, error={}", conversationId, e.getMessage());
        }
    }

    /**
     * 大消息外存化（v3.13 批次 2.3）：委托 {@link io.lumina.agent.tool.spill.HistorySpiller}，
     * 未装配/未启用/未超阈值时原样返回
     */
    private String spillHistory(String role, String conversationId, String content) {
        return historySpiller != null
                ? historySpiller.spillIfNeeded(role, conversationId, content)
                : content;
    }

    /**
     * 决策型生命周期 Hook（v3.14 批次 3.1）：UserPromptSubmit——拒绝抛
     * {@link BusinessException} 终止回合（同步路径转失败结果/流式路径转 ERROR 流，理由对调用方可见）；
     * 可替换输入（替换后的输入参与模型路由与记忆落库）、追加附加上下文
     */
    private String applyUserPromptHook(String businessType, String task, AgentConfig agentConfig,
                                       String conversationId, boolean streaming) {
        if (hookInvoker == null || !hookInvoker.isEnabled()) {
            return task;
        }
        HookDecision decision = hookInvoker.onUserPromptSubmit(new AgentLifecycleHook.PromptSubmitInput(
                businessType, agentConfig.getAgentId(), agentConfig.getAgentName(),
                conversationId, BaseContext.getSessionMode(), task, streaming));
        if (decision.denied()) {
            throw new BusinessException(ErrorCode.AGENT_INPUT_DENIED,
                    "用户输入被生命周期钩子拒绝: " + decision.reason());
        }
        if (decision.action() == HookDecision.Action.REPLACE_INPUT && decision.replacementInput() != null) {
            log.info("UserPromptSubmit 钩子替换输入: 原长 {} -> 新长 {} 字符",
                    task != null ? task.length() : 0, decision.replacementInput().length());
            task = decision.replacementInput();
        }
        if (decision.additionalContext() != null && !decision.additionalContext().isBlank()) {
            task = (task != null ? task : "") + "\n\n[钩子注入的附加上下文]\n" + decision.additionalContext();
        }
        return task;
    }

    /**
     * SessionStart 钩子：会话首轮（没有历史）注入会话级上下文。
     * 首轮判断用本轮开始时的历史快照（已剔除在途的当前用户消息）——否则 Service 层先落库的本轮消息
     * 会让首轮被当成非首轮
     */
    private String applySessionStartHook(String businessType, String task, AgentConfig agentConfig,
                                         String conversationId, ConversationHistory history) {
        if (hookInvoker == null || !hookInvoker.isEnabled() || conversationId == null || !history.firstTurn()) {
            return task;
        }
        HookDecision decision = hookInvoker.onSessionStart(new AgentLifecycleHook.SessionStartInput(
                businessType, agentConfig.getAgentId(), agentConfig.getAgentName(), conversationId));
        if (decision.additionalContext() != null && !decision.additionalContext().isBlank()) {
            log.info("SessionStart 钩子注入会话级上下文: {} 字符", decision.additionalContext().length());
            return (task != null ? task : "") + "\n\n[会话开始上下文]\n" + decision.additionalContext();
        }
        return task;
    }

    /**
     * Stop 钩子继续执行时的上下文追加：上一段回答（ASSISTANT）+ 继续指令（USER）
     */
    private List<Msg> buildStopContinuationMessages(List<Msg> current, String assistantText, String reason) {
        List<Msg> next = new ArrayList<>(current);
        if (assistantText != null && !assistantText.isBlank()) {
            next.add(Msg.builder().role(MsgRole.ASSISTANT).textContent(assistantText).build());
        }
        next.add(Msg.builder().role(MsgRole.USER).textContent(
                "[系统继续指令] 生命周期 Stop 钩子判定本轮尚未达到完成标准，请继续执行。理由: " + reason
        ).build());
        return next;
    }

    /** Agent 回复文本（空回复给占位语义，与既有行为一致） */
    private String responseTextOf(Msg agentResponse) {
        return agentResponse.getTextContent() != null
                ? agentResponse.getTextContent()
                : AgentTypeHandler.EMPTY_RESPONSE_TEXT;
    }

    // ==================== 内置 Agent 类型 ====================

    /**
     * ReAct（默认类型）：有 failover 链时逐个 Provider 尝试，否则单模型循环
     */
    private final class ReactHandler implements AgentTypeHandler {

        @Override
        public String type() {
            return AgentTypeRegistry.DEFAULT_TYPE;
        }

        @Override
        public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
            // 检查是否有 failover 链
            List<AgentConfig.FallbackProvider> fallbacks = config.getLlmConfig() != null
                    ? config.getLlmConfig().getFallbackProviders() : null;

            if (fallbacks != null && !fallbacks.isEmpty()) {
                return executeWithFailoverChain(config, messages, fallbacks);
            }
            ModelInput input = ModelInput.of(config, messages);
            ReActAgent agent = createReActAgent(config, input.systemPrompt());
            return llmResilience.execute("agent-call",
                    () -> injectTraceContext(agent.call(input.conversation())).block());
        }

        @Override
        public Flux<StreamChunk> stream(AgentConfig config, List<Msg> messages, String userPrompt,
                                         AgentRuntime runtime) {
            // 与同步路径同一条主备链：流式入口（聊天 / AG-UI / OpenAI 兼容）配了备选 Provider 也要能切换
            List<AgentConfig.FallbackProvider> fallbacks = config.getLlmConfig() != null
                    ? config.getLlmConfig().getFallbackProviders() : null;
            if (fallbacks != null && !fallbacks.isEmpty()) {
                return streamWithFailoverChain(config, messages, fallbacks);
            }
            return reActStream(config, resolveLlmConfig(config), messages);
        }
    }

    /**
     * Plan-Execute：Planner → Executor → Summarizer；流式走 PlanExecuteAgent 的组合流
     */
    private final class PlanAndExecuteHandler implements AgentTypeHandler {

        @Override
        public String type() {
            return "planandexecute";
        }

        @Override
        public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
            return executePlanAndExecute(config, messages);
        }

        @Override
        public Flux<StreamChunk> stream(AgentConfig config, List<Msg> messages, String userPrompt,
                                         AgentRuntime runtime) {
            return buildPlanExecuteStreamFlux(config, userPrompt, messages);
        }
    }

    /**
     * MultiAgent：Supervisor 路由 → 专家执行 → 汇总
     *
     * <p>流式沿用默认实现（工作线程上同步执行、最终回复整段到达）。此前流式路径没有这一支，
     * MultiAgent 类型的 Agent 从聊天 / OpenAI 兼容 / AG-UI 入口进来时静默按 ReAct 执行、专家配置被忽略。
     */
    private final class MultiAgentHandler implements AgentTypeHandler {

        @Override
        public String type() {
            return "multiagent";
        }

        @Override
        public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
            return executeMultiAgent(config, messages);
        }
    }

    /**
     * 续跑段循环（递归 defer：每段完成后再决定是否续段）
     *
     * <p>段间优先消费运行中转向消息（不经 Stop 决策），其次咨询 Stop 钩子；
     * 两者共享每回合续跑预算（转向/Stop continue 均计入）。段间以段内增量产出
     *（ASSISTANT）+ 指令（USER）并入上下文——累积器含前段产出，取段起点偏移切
     * 增量避免上下文重复。达预算上限返回空流放行结束。终态处理（记忆闭合/轮次
     * 事件）在外层组合流统一实施，续段对终端透明。
     */
    private Flux<StreamChunk> stopAwareSegmentStream(
            java.util.function.Function<List<Msg>, Flux<StreamChunk>> segmentBuilder,
            List<Msg> contextMessages, StringBuilder finalResponse,
            java.util.concurrent.atomic.AtomicInteger usedContinues, int maxContinues,
            boolean hooksActive, boolean steeringActive,
            AgentConfig agentConfig, String conversationId) {
        int segmentStart = finalResponse.length();
        return segmentBuilder.apply(contextMessages)
                .concatWith(Flux.defer(() -> {
                    if (usedContinues.get() >= maxContinues) {
                        log.warn("续跑达防循环上限（{} 段：转向消息与 Stop continue 共享预算），强制结束回合", maxContinues);
                        return Flux.empty();
                    }
                    String segmentText = finalResponse.length() > segmentStart
                            ? finalResponse.substring(segmentStart) : "";
                    if (steeringActive) {
                        List<String> steering = steeringMessageStore.drain(conversationId);
                        if (!steering.isEmpty()) {
                            usedContinues.incrementAndGet();
                            log.info("转向消息触发续段（第 {}/{} 段）: conversationId={}, 条数={}",
                                    usedContinues.get(), maxContinues, conversationId, steering.size());
                            List<Msg> steered = buildSteeringContinuationMessages(
                                    contextMessages, segmentText, steering);
                            return stopAwareSegmentStream(segmentBuilder, steered, finalResponse,
                                    usedContinues, maxContinues, hooksActive, steeringActive,
                                    agentConfig, conversationId);
                        }
                    }
                    if (!hooksActive) {
                        return Flux.empty();
                    }
                    HookDecision decision = hookInvoker.onStop(new AgentLifecycleHook.StopInput(
                            agentConfig.getAgentType(), agentConfig.getAgentId(),
                            agentConfig.getAgentName(), conversationId, segmentText,
                            usedContinues.get(), maxContinues));
                    if (decision == null || decision.action() != HookDecision.Action.CONTINUE) {
                        return Flux.empty();
                    }
                    usedContinues.incrementAndGet();
                    log.info("Stop 钩子判定继续执行（第 {}/{} 段）: reason={}",
                            usedContinues.get(), maxContinues, decision.reason());
                    List<Msg> next = buildStopContinuationMessages(contextMessages, segmentText, decision.reason());
                    return stopAwareSegmentStream(segmentBuilder, next, finalResponse,
                            usedContinues, maxContinues, hooksActive, steeringActive,
                            agentConfig, conversationId);
                }));
    }

    // ==================== 只读探索子代理 + 运行中转向（v3.14 批次 3.2） ====================

    /** Explore 型 Agent 约定：agentType = "Explore"（走 ReAct 执行流 + 只读工具面 + 强制 PLAN） */
    static boolean isExploreProfile(AgentConfig config) {
        return config != null && "Explore".equalsIgnoreCase(config.getAgentType());
    }

    /**
     * Explore 工具面过滤决策：仅 Explore 型且分类器可用时阻断不可证明只读的工具；
     * 分类器缺失时退化放行注册（运行时 PLAN 模式仍逐调用拦截，fail-closed 职责在运行期）
     */
    boolean isToolBlockedByExploreProfile(AgentConfig agentConfig, ToolDefinition toolDef) {
        if (!isExploreProfile(agentConfig) || readOnlyClassifier == null) {
            return false;
        }
        return !isProvablyReadOnlyTool(toolDef);
    }

    /**
     * 生效会话模式：Explore 型强制 PLAN——构造性只读的第二道防线
     *（第一道为工具面过滤），即使配置显式 YOLO 也不放行写路径
     */
    static String effectiveSessionMode(AgentConfig config) {
        if (config == null) {
            return null;
        }
        if (isExploreProfile(config)) {
            return "PLAN";
        }
        return config.getSessionMode();
    }

    /**
     * 注册期只读判定：分类证据（名单/readOnlyHint/空参数启发式）。
     * code.execute 的启发式在注册期以空参数评估（宽松），运行期由 PLAN 模式
     * 以真实代码逐调用权威判定
     */
    private boolean isProvablyReadOnlyTool(ToolDefinition toolDef) {
        try {
            return readOnlyClassifier.isProvablyReadOnly(new io.lumina.agent.tool.security.ToolExecutionContext(
                    toolDef.getName(), toolDef.getCategory(), "{}",
                    null, null, null, toolDef.getReadOnlyHint()));
        } catch (Exception e) {
            log.warn("注册期只读判定异常，按不可证明处理: tool={}, error={}", toolDef.getName(), e.getMessage());
            return false;
        }
    }

    private boolean isSteeringEnabled() {
        return steeringMessageStore != null && agentProperties.getSteering().isEnabled();
    }

    /**
     * 执行入口消费积压转向消息（并入任务描述；一次性消费）
     */
    private String appendPendingSteering(String task, String conversationId) {
        if (!isSteeringEnabled() || conversationId == null) {
            return task;
        }
        List<String> messages = steeringMessageStore.drain(conversationId);
        if (messages.isEmpty()) {
            return task;
        }
        log.info("执行入口消费转向消息: conversationId={}, 条数={}", conversationId, messages.size());
        return (task != null ? task : "") + "\n\n[用户运行中转向指令]\n" + String.join("\n", messages);
    }

    /**
     * 转向续跑的上下文追加：上一段回答（ASSISTANT）+ 转向指令（USER，正规注入）
     */
    private List<Msg> buildSteeringContinuationMessages(List<Msg> current, String assistantText,
                                                        List<String> steeringMessages) {
        List<Msg> next = new ArrayList<>(current);
        if (assistantText != null && !assistantText.isBlank()) {
            next.add(Msg.builder().role(MsgRole.ASSISTANT).textContent(assistantText).build());
        }
        next.add(Msg.builder().role(MsgRole.USER).textContent(
                "[用户运行中转向指令] " + String.join("\n", steeringMessages)
                        + "\n（请据此调整后续行动方向）").build());
        return next;
    }

    /**
     * 每回合额外执行段预算：steering 启用时取两配置较大值并统一覆盖
     *（转向续跑与 Stop 钩子 continue 共享同一预算，防无限续跑）
     */
    int segmentContinuesBudget(boolean hooksActive) {
        boolean steeringActive = isSteeringEnabled();
        if (steeringActive) {
            return Math.max(agentProperties.getSteering().getMaxSegmentContinues(),
                    hooksActive ? agentProperties.getHooks().getMaxStopContinues() : 0);
        }
        return agentProperties.getHooks().getMaxStopContinues();
    }

    /**
     * 构建 Plan-Execute 流式 Flux
     */
    private Flux<StreamChunk> buildPlanExecuteStreamFlux(AgentConfig agentConfig, String userPrompt,
                                                          List<Msg> contextMessages) {
        // 系统提示（模板 + 上下文段）与对话消息分离；历史上下文按 Token 预算装填（替代固定 6 条 x 500 字符）
        ModelInput input = ModelInput.of(agentConfig, contextMessages);
        String conversationContext = buildPlanConversationContext(input.conversation());

        AgentConfig.LLMConfig llmConfig = resolveLlmConfig(agentConfig);
        String modelKey = buildModelCacheKey(llmConfig);
        Model model = modelCache.get(modelKey, k -> {
            String resolvedApiKey = (llmConfig.getApiKey() != null && !llmConfig.getApiKey().isEmpty())
                    ? llmConfig.getApiKey() : getApiKey();
            return chatModelFactory.create(llmConfig, agentProperties.getLlm(), resolvedApiKey);
        });
        Toolkit toolkit = resolveToolkit(agentConfig);

        PlanExecuteAgent peAgent = new PlanExecuteAgent(model, toolkit,
                userPrompt != null ? userPrompt : "", input.systemPrompt() + "\n\n" + conversationContext);

        // 流式场景不包裹 resilience（Flux 是 lazy 的，内部各子任务的 block() 调用
        // 已是同步点，熔断器对 Flux 组装无意义；错误由调用方的 onErrorResume 兜底）
        return peAgent.executeStream();
    }

    /**
     * 从 AgentScope 响应中提取 Token 使用量
     *
     * <p>响应上带的是最后一次模型调用的用量。多轮执行（推理 → 工具 → 推理…、子 Agent、续写）真正的消耗是
     * 各次模型调用之和——推理链逐步记的就是这个和（与成本账本同源）。有 Trace 上下文且记到了用量时以它为准，
     * 否则退回响应上的用量。
     */
    ExecuteResult.TokenUsage extractTokenUsage(Msg response,
                                               io.lumina.agent.tracing.TraceContext traceCtx) {
        ExecuteResult.TokenUsage fromResponse = ExecuteResult.TokenUsage.of(response);
        if (traceCtx == null || traceCtx.getTotalTokens() <= 0) {
            if (fromResponse != null) {
                log.debug("Token 使用量: input={}, output={}, total={}",
                        fromResponse.getPromptTokens(), fromResponse.getCompletionTokens(), fromResponse.getTotalTokens());
            }
            return fromResponse;
        }
        ExecuteResult.TokenUsage tokenUsage = new ExecuteResult.TokenUsage();
        tokenUsage.setPromptTokens(traceCtx.getTotalPromptTokens());
        tokenUsage.setCompletionTokens(traceCtx.getTotalCompletionTokens());
        tokenUsage.setTotalTokens(traceCtx.getTotalTokens());
        log.debug("Token 使用量（推理链逐步合计）: input={}, output={}, total={}",
                tokenUsage.getPromptTokens(), tokenUsage.getCompletionTokens(), tokenUsage.getTotalTokens());
        return tokenUsage;
    }

    /**
     * 流式的最终分片上带的总用量，换成推理链逐步记的总和（口径同 {@link #extractTokenUsage(Msg, TraceContext)}）
     */
    static StreamChunk withTraceUsage(StreamChunk chunk, io.lumina.agent.tracing.TraceContext traceCtx) {
        if (chunk == null || chunk.tokenUsage() == null || traceCtx == null || traceCtx.getTotalTokens() <= 0) {
            return chunk;
        }
        ExecuteResult.TokenUsage tokenUsage = new ExecuteResult.TokenUsage();
        tokenUsage.setPromptTokens(traceCtx.getTotalPromptTokens());
        tokenUsage.setCompletionTokens(traceCtx.getTotalCompletionTokens());
        tokenUsage.setTotalTokens(traceCtx.getTotalTokens());
        return new StreamChunk(chunk.type(), chunk.content(), chunk.last(), tokenUsage);
    }

    /**
     * 创建 AgentScope ReActAgent
     *
     * <p>ChatModel 和 Toolkit 走 Caffeine 缓存（重量级、无状态），ReActAgent 每次调用新建。
     *
     * <p>不接 SDK 的 AgentStateStore：会话历史只由引擎加载（{@link MemoryManager} 的历史经预算 / 修剪 /
     * 压缩后每次调用显式传入）。接上之后 SDK 会把它持久化的完整上下文拼在入参前面——历史出现两遍、
     * 随轮次无限增长，而且绕开引擎的预算裁剪、压缩与溢出恢复。实例也不跨调用复用：
     * 同一个实例第二次 call 会带上第一次的输入（SDK 的实例内状态）。
     *
     * @param systemPrompt 本次的系统提示（已解析的模板 + 上下文段，见 {@link ModelInput#of}）
     */
    private ReActAgent createReActAgent(AgentConfig config, String systemPrompt) {
        return createReActAgent(config, resolveLlmConfig(config), systemPrompt);
    }

    /** 模型配置由调用方指定（主备链上换 Provider 时用）：其余构建与默认路径完全一致 */
    private ReActAgent createReActAgent(AgentConfig config, AgentConfig.LLMConfig llmConfig, String systemPrompt) {
        String modelKey = buildModelCacheKey(llmConfig);
        Model model = modelCache.get(modelKey, k -> {
            log.info("ChatModel 缓存未命中，创建模型: type={}, model={}",
                    llmConfig.getModelType(), llmConfig.getModelName());
            // 仅当 Agent 专属配置未提供 apiKey 时，才回退到全局 key（避免 eager 求值抛异常）
            String resolvedApiKey = (llmConfig.getApiKey() != null && !llmConfig.getApiKey().isEmpty())
                    ? llmConfig.getApiKey()
                    : getApiKey();
            return chatModelFactory.create(llmConfig, agentProperties.getLlm(), resolvedApiKey);
        });

        Toolkit toolkit = resolveToolkit(config);

        ReActAgent.Builder agentBuilder = ReActAgent.builder()
                .name(config.getAgentName() != null ? config.getAgentName() : "LuminaAgent")
                .sysPrompt(systemOrDefault(systemPrompt))
                .model(model)
                .toolkit(toolkit);

        // 循环迭代限制（防止死循环烧 Token）
        int maxIters = config.getMaxIterations() != null
                ? config.getMaxIterations()
                : agentProperties.getMaxIterations();
        agentBuilder.maxIters(maxIters);
        log.debug("ReActAgent maxIters={}", maxIters);

        // 结构化输出（可选，通过 GenerateOptions.responseFormat 配置）
        if (config.getStructuredOutputMode() != null) {
            try {
                io.agentscope.core.formatter.ResponseFormat format;
                String mode = config.getStructuredOutputMode().toUpperCase();
                if ("JSON_OBJECT".equals(mode)) {
                    format = io.agentscope.core.formatter.ResponseFormat.jsonObject();
                } else if ("TEXT".equals(mode)) {
                    format = io.agentscope.core.formatter.ResponseFormat.text();
                } else {
                    format = io.agentscope.core.formatter.ResponseFormat.jsonObject(); // 默认 JSON
                }

                io.agentscope.core.model.GenerateOptions options =
                        io.agentscope.core.model.GenerateOptions.builder().responseFormat(format).build();
                agentBuilder.generateOptions(options);
                log.info("结构化输出已启用: mode={}", config.getStructuredOutputMode());
            } catch (Exception e) {
                log.warn("结构化输出配置失败: {}", e.getMessage());
            }
        }

        configureRag(agentBuilder, config);

        return agentBuilder.build();
    }

    @Override
    public void evictCache(Long agentId) {
        if (agentId != null) {
            toolkitCache.invalidate(agentId);
            log.info("已清除 Agent Toolkit 缓存: agentId={}", agentId);
        }
    }

    /**
     * 解析 LLM 配置（优先使用传入配置，否则用全局默认填充）
     */
    private AgentConfig.LLMConfig resolveLlmConfig(AgentConfig config) {
        AgentConfig.LLMConfig llmConfig = config.getLlmConfig();
        if (llmConfig != null) {
            return llmConfig;
        }
        LuminaAgentProperties.LLMConfig defaults = agentProperties.getLlm();
        AgentConfig.LLMConfig resolved = new AgentConfig.LLMConfig();
        resolved.setModelType(defaults.getType());
        resolved.setModelName(defaults.getModel());
        resolved.setApiKey(getApiKey());
        resolved.setBaseUrl(defaults.getBaseUrl());
        resolved.setVertexAi(defaults.getVertexAi());
        resolved.setProjectId(defaults.getProjectId());
        resolved.setLocation(defaults.getLocation());
        resolved.setTemperature(defaults.getTemperature());
        resolved.setMaxTokens(defaults.getMaxTokens());
        resolved.setStream(defaults.getStream());
        resolved.setEnableThinking(defaults.getEnableThinking());
        resolved.setTopP(defaults.getTopP());
        resolved.setFrequencyPenalty(defaults.getFrequencyPenalty());
        resolved.setPresencePenalty(defaults.getPresencePenalty());
        resolved.setSeed(defaults.getSeed());
        resolved.setTopK(defaults.getTopK());
        resolved.setThinkingBudget(defaults.getThinkingBudget());
        resolved.setReasoningEffort(defaults.getReasoningEffort());
        return resolved;
    }

    /**
     * 构建 ChatModel 缓存 Key（由所有影响模型创建的配置字段组成，apiKey 走 SHA-256 摘要避免明文）
     */
    private String buildModelCacheKey(AgentConfig.LLMConfig config) {
        return String.join("|",
                str(config.getModelType()),
                str(config.getModelName()),
                hashSensitive(config.getApiKey()),
                str(config.getBaseUrl()),
                str(config.getVertexAi()),
                str(config.getProjectId()),
                str(config.getLocation()),
                str(config.getTemperature()),
                str(config.getMaxTokens()),
                str(config.getStream()),
                str(config.getEnableThinking()),
                str(config.getTopP()),
                str(config.getFrequencyPenalty()),
                str(config.getPresencePenalty()),
                str(config.getSeed()),
                str(config.getTopK()),
                str(config.getThinkingBudget()),
                str(config.getReasoningEffort()));
    }

    /**
     * 解析 Toolkit（按 agentId 缓存；agentId 为 null 时不缓存，每次新建）
     */
    private Toolkit resolveToolkit(AgentConfig config) {
        Long agentId = config.getAgentId();
        if (agentId == null) {
            return buildToolkit(config);
        }
        return toolkitCache.get(agentId, k -> {
            log.info("Toolkit 缓存未命中，构建工具集: agentId={}", agentId);
            return buildToolkit(config);
        });
    }

    private Toolkit buildToolkit(AgentConfig agentConfig) {
        Toolkit toolkit = new Toolkit();
        registerToolsToToolkit(toolkit, agentConfig != null ? agentConfig.getToolConfig() : null, agentConfig);
        return toolkit;
    }

    private static String str(Object value) {
        return value != null ? value.toString() : "null";
    }

    /**
     * 对敏感字段（如 API Key）做 SHA-256 摘要，截取前 16 位十六进制，避免明文出现在缓存 Key / 日志中
     */
    private static String hashSensitive(String value) {
        if (value == null || value.isEmpty()) {
            return "null";
        }
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    /**
     * 配置 RAG 知识库（当 Knowledge bean 存在且 RAG 启用时注入）
     *
     * <p>GENERIC 模式：每次提问自动检索 Top-K 相似片段注入上下文。
     * <p>AGENTIC 模式：Agent 自行决定是否调用知识检索工具。
     *
     * @param agentBuilder ReActAgent 构建器
     * @param config Agent 配置
     */
    private void configureRag(ReActAgent.Builder agentBuilder, AgentConfig config) {
        if (knowledge == null) {
            log.debug("RAG 未启用（Knowledge bean 不存在），Agent 不具备知识库检索能力");
            return;
        }

        RAGMode ragMode = parseRagMode(ragProperties != null ? ragProperties.getMode() : "generic");
        int limit = ragProperties != null ? ragProperties.getRetrieve().getLimit() : 3;
        double scoreThreshold = ragProperties != null ? ragProperties.getRetrieve().getScoreThreshold() : 0.3;

        RetrieveConfig retrieveConfig = RetrieveConfig.builder()
                .limit(limit)
                .scoreThreshold(scoreThreshold)
                .build();

        agentBuilder
                .knowledge(scopedKnowledge(config.getKnowledgeBaseIds()))
                .ragMode(ragMode)
                .retrieveConfig(retrieveConfig);

        log.info("RAG 知识库已注入 Agent: mode={}, limit={}, scoreThreshold={}, kbIds={}",
                ragMode, limit, scoreThreshold, config.getKnowledgeBaseIds());
    }

    /**
     * 构建 RAG 检索来源流（在 Agent 执行前推送命中的知识库片段）
     *
     * <p>使用与 configureRag 相同的检索参数（limit、scoreThreshold），
     * 将命中的文档片段封装为 {@link StreamChunk}（type=RAG_SOURCES）推送给前端。
     * RAG 未启用或检索失败时返回空流，不影响后续 Agent 执行。
     *
     * @param task 用户任务描述
     * @param config Agent 配置
     * @param traceCtx 本次执行的 Trace 上下文（检索证据进 Trace 步骤与审计，可空）
     * @return RAG 来源事件流（0 或 1 个 chunk）
     */
    private Flux<StreamChunk> buildRagSourcesFlux(String task, AgentConfig config,
                                                  io.lumina.agent.tracing.TraceContext traceCtx) {
        if (knowledge == null) {
            return Flux.empty();
        }

        int limit = ragProperties != null ? ragProperties.getRetrieve().getLimit() : 3;
        double scoreThreshold = ragProperties != null ? ragProperties.getRetrieve().getScoreThreshold() : 0.3;

        return scopedKnowledge(config.getKnowledgeBaseIds()).retrieve(task, RetrieveConfig.builder()
                        .limit(limit)
                        .scoreThreshold(scoreThreshold)
                        .build())
                .flatMap(docs -> {
                    if (docs == null || docs.isEmpty()) {
                        return Mono.empty();
                    }

                    // Trace 步骤 + 检索证据审计
                    if (traceCollector != null && !docs.isEmpty()) {
                        traceCollector.recordRetrievalEvidence(traceCtx, task, docIdsOf(docs), docs.size(), topScoreOf(docs));
                    }

                    List<java.util.Map<String, Object>> sources = new ArrayList<>();
                    for (var doc : docs) {
                        var meta = doc.getMetadata();
                        java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
                        item.put("content", meta != null ? meta.getContentText() : "");
                        item.put("score", doc.getScore() != null ? doc.getScore() : 0);
                        item.put("docId", meta != null && meta.getDocId() != null ? meta.getDocId() : "");
                        sources.add(item);
                    }
                    try {
                        String json = JsonUtils.OBJECT_MAPPER.writeValueAsString(sources);
                        return Mono.just(new StreamChunk(StreamEventType.RAG_SOURCES, json, false));
                    } catch (Exception e) {
                        log.warn("RAG 来源序列化失败: {}", e.getMessage());
                        return Mono.<StreamChunk>empty();
                    }
                })
                .flux()
                .onErrorResume(e -> {
                    log.warn("RAG 检索来源获取失败: {}", e.getMessage());
                    return Flux.empty();
                });
    }

    /**
     * 创建限定当前 Agent 已挂载知识库的检索视图。
     *
     * <p>未挂载知识库时不返回任何检索结果，避免 Agent 读取同租户下未授权的知识库内容。
     */
    private Knowledge scopedKnowledge(List<Long> knowledgeBaseIds) {
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty()) {
            return new Knowledge() {
                @Override
                public Mono<Void> addDocuments(List<io.agentscope.core.rag.model.Document> documents) {
                    return knowledge.addDocuments(documents);
                }

                @Override
                public Mono<List<io.agentscope.core.rag.model.Document>> retrieve(
                        String query, RetrieveConfig retrieveConfig) {
                    return Mono.just(Collections.emptyList());
                }
            };
        }

        Set<Long> allowedKbIds = new HashSet<>(knowledgeBaseIds);
        return new Knowledge() {
            @Override
            public Mono<Void> addDocuments(List<io.agentscope.core.rag.model.Document> documents) {
                return knowledge.addDocuments(documents);
            }

            @Override
            public Mono<List<io.agentscope.core.rag.model.Document>> retrieve(
                    String query, RetrieveConfig retrieveConfig) {
                // 先按候选池取、再按挂载的知识库过滤、截回 limit：直接按 limit 取，前几个候选若是别的知识库里相近的片段，
                // 过滤后就不剩几个了（见 ScopedRetrieval）
                return ScopedRetrieval.retrieve(knowledge, query, retrieveConfig, retrievePoolSize(),
                                document -> allowedKbIds.contains(resolveKnowledgeBaseId(document)))
                        // Agent 内部发起的检索同样留证据（同步 / 流式、ReAct / Plan / MultiAgent 各路径都经过这里）
                        .doOnNext(documents -> {
                            if (traceCollector != null && !documents.isEmpty()) {
                                traceCollector.recordRetrievalEvidence(query, docIdsOf(documents),
                                        documents.size(), topScoreOf(documents));
                            }
                        });
            }
        };
    }

    /** 范围过滤前的候选数（RAG 配置没加载到时用默认值） */
    private int retrievePoolSize() {
        return ragProperties != null && ragProperties.getRetrieve() != null
                ? ragProperties.getRetrieve().getPoolSize() : ScopedRetrieval.DEFAULT_POOL_SIZE;
    }

    /** 命中文档的文档 ID（按得分倒序，缺失的记为空串） */
    private static List<String> docIdsOf(List<io.agentscope.core.rag.model.Document> documents) {
        List<String> docIds = new ArrayList<>();
        for (var doc : documents) {
            docIds.add(doc.getMetadata() != null && doc.getMetadata().getDocId() != null
                    ? doc.getMetadata().getDocId() : "");
        }
        return docIds;
    }

    /** 最高得分（列表按得分倒序；缺失记 0） */
    private static double topScoreOf(List<io.agentscope.core.rag.model.Document> documents) {
        return documents.get(0).getScore() != null ? documents.get(0).getScore() : 0;
    }

    private Long resolveKnowledgeBaseId(io.agentscope.core.rag.model.Document document) {
        Long kbId = toLong(document.getPayloadValue("kb_id"));
        return kbId != null ? kbId : toLong(document.getPayloadValue("kbId"));
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return value != null ? Long.parseLong(String.valueOf(value)) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 解析 RAG 模式字符串为枚举
     *
     * @param mode 模式字符串（generic/agentic/none，大小写不敏感）
     * @return RAGMode 枚举（默认 GENERIC）
     */
    RAGMode parseRagMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return RAGMode.GENERIC;
        }
        try {
            return RAGMode.valueOf(mode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            log.warn("未知 RAG 模式: {}，回退到 GENERIC", mode);
            return RAGMode.GENERIC;
        }
    }

    /**
     * 注册工具到 AgentScope Toolkit
     *
     * <p>将 EnhancedToolManager 管理的工具动态适配为 AgentTool 并注册到 Toolkit。
     * 支持从 @AgentTool 注解扫描的工具自动注册。
     */
    private void registerToolsToToolkit(Toolkit toolkit, AgentConfig.ToolConfig toolConfig,
                                        AgentConfig agentConfig) {
        if (enhancedToolManager == null) {
            log.debug("EnhancedToolManager 未配置，跳过工具注册");
            return;
        }

        List<ToolDefinition> tools = enhancedToolManager.getAllTools();
        if (tools == null || tools.isEmpty()) {
            log.info("未发现可注册的工具");
            return;
        }

        boolean exploreProfile = isExploreProfile(agentConfig);
        if (exploreProfile && readOnlyClassifier == null) {
            log.warn("Explore 型 Agent 缺少只读分类器，工具面退化为白名单（运行时 PLAN 模式仍强制拦截写调用）");
        }

        // 如果 Agent 配置了指定工具列表，只注册这些工具
        java.util.Set<String> allowedTools = null;
        if (toolConfig != null && toolConfig.getTools() != null && !toolConfig.getTools().isEmpty()) {
            // 显式的"一个工具都不要"（只做知识问答、不碰任何工具的 Agent）：空白名单的含义是"全部工具"，写不出来，
            // 所以白名单里只写 none 表示不要。必须是空集而不是 null——null 就是"不过滤"
            if (AgentConfig.ToolConfig.isNoTools(toolConfig.getTools())) {
                allowedTools = java.util.Collections.emptySet();
                log.info("Agent 显式不使用任何工具（白名单为 {}）", AgentConfig.ToolConfig.NO_TOOLS);
            } else {
                allowedTools = new java.util.HashSet<>(toolConfig.getTools());
                log.info("Agent 限定工具: {}", allowedTools);
            }
        } else {
            log.warn("Agent 未配置工具白名单（toolConfig.tools 为空），将注册全部已发现工具。建议显式配置白名单以限制工具暴露面");
        }

        int registeredCount = 0;
        for (ToolDefinition toolDef : tools) {
            try {
                if (!toolDef.isEnabled()) {
                    log.debug("跳过未启用的工具: {}", toolDef.getName());
                    continue;
                }

                // 按 Agent 配置过滤工具
                if (allowedTools != null && !allowedTools.contains(toolDef.getName())) {
                    log.debug("跳过未授权工具: {}（不在 Agent 工具列表中）", toolDef.getName());
                    continue;
                }

                // Explore 型只读探索子代理（v3.14 批次 3.2）：工具面 = 可证明只读集
                //（构造性只读——配置误加写工具也不注册；双保险见 effectiveSessionMode 强制 PLAN）
                if (isToolBlockedByExploreProfile(agentConfig, toolDef)) {
                    log.info("Explore 型 Agent 跳过非只读工具: {}（只读证据不足）", toolDef.getName());
                    continue;
                }

                // 安全管线启用时传入适配器（拦截器→审批→单调守卫，fail-closed）；
                // 结果外存化器/生命周期钩子调用器/转向消息存储一并传入（各自独立开关，互不联动——
                // 引擎侧按开关注入，适配器只判空）
                io.lumina.agent.tool.security.ToolSecurityPipeline securityPipeline =
                        agentProperties.getTool().getSecurity().isEnabled() ? toolSecurityPipeline : null;
                io.lumina.agent.steering.SteeringMessageStore steeringStore =
                        agentProperties.getSteering().isEnabled() ? steeringMessageStore : null;
                ToolDefinitionToAgentToolAdapter adapter =
                        new ToolDefinitionToAgentToolAdapter(toolDef, toolInvocationRecorder, toolCircuitBreaker, meterRegistry,
                                agentProperties.getTool().getExecutionTimeoutMs(), securityPipeline, toolResultSpiller,
                                hookInvoker, steeringStore);
                toolkit.registerAgentTool(adapter);
                registeredCount++;
                log.info("工具已注册: {} (分类: {})", toolDef.getName(),
                        toolDef.getCategory() != null ? toolDef.getCategory() : "default");

            } catch (Exception e) {
                log.error("注册工具失败: {}", toolDef.getName(), e);
            }
        }

        log.info("工具注册完成: 共 {} 个工具，成功注册 {} 个", tools.size(), registeredCount);
    }

    /**
     * 获取 LLM API Key
     *
     * <p>优先级：Spring 配置 lumina.agent.llm.api-key → LLM_API_KEY 环境变量
     * → DASHSCOPE_API_KEY 环境变量（向后兼容，已废弃）
     */
    private String getApiKey() {
        String apiKey = agentProperties.getLlm().getApiKey();
        if (apiKey == null || apiKey.isEmpty()) {
            apiKey = System.getenv("LLM_API_KEY");
        }
        if (apiKey == null || apiKey.isEmpty()) {
            apiKey = System.getenv("DASHSCOPE_API_KEY");
            if (apiKey != null && !apiKey.isEmpty()) {
                log.warn("检测到使用 DASHSCOPE_API_KEY 环境变量，该变量已废弃，请改用 LLM_API_KEY");
            }
        }
        if (apiKey == null || apiKey.isEmpty()) {
            log.error("未配置 LLM API Key（lumina.agent.llm.api-key 或 LLM_API_KEY），Agent 无法执行");
            throw new IllegalStateException("LLM API Key 未配置，请在 Nacos 或环境变量中设置 lumina.agent.llm.api-key 或 LLM_API_KEY");
        }
        return apiKey;
    }


}
