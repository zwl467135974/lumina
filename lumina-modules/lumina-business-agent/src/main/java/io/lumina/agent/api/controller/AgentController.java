package io.lumina.agent.api.controller;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.agent.api.dto.CreateAgentDTO;
import io.lumina.agent.api.dto.AgentTaskRequestDTO;
import io.lumina.agent.api.dto.MultimodalRequestDTO;
import io.lumina.agent.api.vo.AgentModelDefaultsVO;
import io.lumina.agent.api.vo.AgentTaskVO;
import io.lumina.agent.api.vo.AgentVO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentTaskDO;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.model.MultimodalImage;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.service.IdempotencyGuard;
import io.lumina.agent.service.KnowledgeBaseService;
import io.lumina.common.core.ErrorCode;
import io.lumina.framework.audit.annotation.Audit;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.CollectionUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import reactor.core.publisher.Flux;

import jakarta.validation.Valid;
import java.util.List;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;

/**
 * Agent Controller
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Tag(name = "Agent 管理", description = "Agent 全生命周期：创建/更新/删除/执行（同步/异步/流式/多模态）")
@RestController
@RequirePermission("agent:list")
@RequestMapping("/api/v1/agents")
@Validated
@RequiredArgsConstructor
public class AgentController {

    private static final int MAX_IMAGE_COUNT = 5;

    private static final long MAX_IMAGE_SIZE = 10L * 1024L * 1024L;

    private static final Set<String> SUPPORTED_IMAGE_TYPES = Set.of(
            MediaType.IMAGE_PNG_VALUE,
            MediaType.IMAGE_JPEG_VALUE,
            "image/webp"
    );

    private final AgentService agentService;

    private final AgentTaskService agentTaskService;

    private final io.lumina.agent.service.AgentTaskResumeService agentTaskResumeService;

    private final io.lumina.agent.service.AgentTaskBatchService agentTaskBatchService;

    private final io.lumina.agent.service.AgentTemplateService agentTemplateService;

    private final ConversationService conversationService;

    private final ObjectMapper objectMapper;

    private final KnowledgeBaseService knowledgeBaseService;

    private final IdempotencyGuard idempotencyGuard;

    /** 全局默认模型配置（Agent 没有专属配置时运行时用的那个） */
    private final LuminaAgentProperties agentProperties;

    /** 幂等键请求头：客户端每次发送动作生成一个，同一键在窗口内只执行一次 */
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    /**
     * 创建 Agent
     */
    @Audit(module = "agent", action = "CREATE", description = "创建Agent")
    @Operation(summary = "创建 Agent")
    @PostMapping
    @RequirePermission("agent:create")
    public R<AgentVO> createAgent(@Valid @RequestBody CreateAgentDTO dto) {
        log.info("创建 Agent: {}", dto.getAgentName());

        Agent agent = toDomain(dto);

        Agent createdAgent = agentService.createAgent(agent);

        // 挂载知识库（中间表 lumina_agent_knowledge_base）
        if (dto.getKnowledgeBaseIds() != null && !dto.getKnowledgeBaseIds().isEmpty()) {
            for (Long kbId : dto.getKnowledgeBaseIds()) {
                try {
                    knowledgeBaseService.mountKnowledgeBase(createdAgent.getAgentId(), kbId);
                } catch (Exception e) {
                    log.warn("挂载知识库失败 agentId={}, kbId={}: {}", createdAgent.getAgentId(), kbId, e.getMessage());
                }
            }
        }

        AgentVO vo = toVO(createdAgent);
        vo.setKnowledgeBaseIds(dto.getKnowledgeBaseIds());

        return R.success(vo);
    }

    /**
     * 更新 Agent
     */
    @Audit(module = "agent", action = "UPDATE", description = "更新Agent")
    @Operation(summary = "更新 Agent")
    @PutMapping("/{id}")
    @RequirePermission("agent:update")
    public R<AgentVO> updateAgent(
            @PathVariable("id") Long id,
            @Valid @RequestBody CreateAgentDTO dto) {
        log.info("更新 Agent: id={}", id);

        // 空对象 = 清除专属配置、回到全局默认；不带这个字段（null）才是"不改"
        boolean clearLlmConfig = dto.getLlmConfig() != null && isBlankConfig(dto.getLlmConfig());
        if (!clearLlmConfig) {
            // 先于 toDomain：它会把 llmConfig 序列化成 JSON 文本
            keepSavedApiKeys(id, dto.getLlmConfig());
        }
        Agent agent = toDomain(dto);
        if (clearLlmConfig) {
            // 空串会落库（null 被 Service 当成"不改"跳过）；运行时空配置 = 全局默认
            agent.setLlmConfig("");
        }
        // 空数组 = 恢复为全部可用工具（空白名单在后端的含义）：不带这个字段（null）才是不改
        if (dto.getTools() != null && dto.getTools().isEmpty()) {
            agent.setTools("");
        }

        Agent updatedAgent = agentService.updateAgent(id, agent);

        // 知识库挂载 diff：新增的 mount、移除的 unmount
        if (dto.getKnowledgeBaseIds() != null) {
            syncKnowledgeBases(id, dto.getKnowledgeBaseIds());
        }

        AgentVO vo = toVO(updatedAgent);
        vo.setKnowledgeBaseIds(knowledgeBaseService.getAgentKnowledgeBaseIds(id));

        return R.success(vo);
    }

    /**
     * 全局默认模型配置（Agent 没有专属配置时运行时用的那个）：只给表单判断"能不能直接继承"，不返回 Key
     */
    @Operation(summary = "全局默认模型配置")
    @GetMapping("/model-defaults")
    public R<AgentModelDefaultsVO> getModelDefaults() {
        return R.success(toModelDefaults(agentProperties.getLlm()));
    }

    static AgentModelDefaultsVO toModelDefaults(LuminaAgentProperties.LLMConfig defaults) {
        AgentModelDefaultsVO vo = new AgentModelDefaultsVO();
        vo.setModelType(defaults.getType());
        vo.setModelName(defaults.getModel());
        vo.setBaseUrl(defaults.getBaseUrl());
        vo.setApiKeyConfigured(StringUtils.hasText(defaults.getApiKey()));
        return vo;
    }

    /**
     * 更新时没有重新输入 API Key：沿用已保存的 Key（主 Provider 与每个备选 Provider 各自判断）
     *
     * <p>接口回显的 llmConfig 里 Key 是脱敏后的 null，前端不重新输入就原样带回；
     * 这里是整段替换，不补回去的话已保存的 Key 会被清空。
     */
    private void keepSavedApiKeys(Long agentId, CreateAgentDTO.LlmConfigDTO incoming) {
        if (incoming == null) {
            return;
        }
        boolean primaryMissing = !StringUtils.hasText(incoming.getApiKey());
        List<CreateAgentDTO.FallbackProviderDTO> fallbacksMissing = configuredFallbacks(incoming).stream()
                .filter(fallback -> !StringUtils.hasText(fallback.getApiKey()))
                .toList();
        if (!primaryMissing && fallbacksMissing.isEmpty()) {
            return;
        }
        String saved = agentService.getAgentById(agentId).getLlmConfig();
        if (!StringUtils.hasText(saved)) {
            return;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode savedRoot = objectMapper.readTree(saved);
            if (primaryMissing) {
                String savedApiKey = savedRoot.path("apiKey").asText(null);
                if (StringUtils.hasText(savedApiKey)) {
                    incoming.setApiKey(savedApiKey);
                }
            }
            for (CreateAgentDTO.FallbackProviderDTO fallback : fallbacksMissing) {
                String savedApiKey = savedFallbackApiKey(savedRoot.path("fallbackProviders"), fallback);
                if (StringUtils.hasText(savedApiKey)) {
                    fallback.setApiKey(savedApiKey);
                }
            }
        } catch (Exception e) {
            // 已保存的配置不是合法 JSON：按没有 Key 处理（运行时对空 Key 回退到全局 Key）
            log.debug("读取已保存的 API Key 失败，按未保存处理: agentId={}, {}", agentId, e.getMessage());
        }
    }

    /**
     * 已保存的备选 Provider 里同一家（协议 + 模型 + 地址都相同）的 Key；没有则返回 null
     */
    static String savedFallbackApiKey(com.fasterxml.jackson.databind.JsonNode savedFallbacks,
                                      CreateAgentDTO.FallbackProviderDTO incoming) {
        if (savedFallbacks == null || !savedFallbacks.isArray()) {
            return null;
        }
        for (com.fasterxml.jackson.databind.JsonNode saved : savedFallbacks) {
            if (Objects.equals(normalize(saved.path("modelType").asText(null)), normalize(incoming.getModelType()))
                    && Objects.equals(normalize(saved.path("modelName").asText(null)), normalize(incoming.getModelName()))
                    && Objects.equals(normalize(saved.path("baseUrl").asText(null)), normalize(incoming.getBaseUrl()))) {
                String apiKey = saved.path("apiKey").asText(null);
                return StringUtils.hasText(apiKey) ? apiKey : null;
            }
        }
        return null;
    }

    private static String normalize(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    /**
     * 专属配置里什么都没填（备选 Provider 只算填了模型名的行）
     */
    static boolean isBlankConfig(CreateAgentDTO.LlmConfigDTO config) {
        return !StringUtils.hasText(config.getModelType())
                && !StringUtils.hasText(config.getModelName())
                && !StringUtils.hasText(config.getApiKey())
                && !StringUtils.hasText(config.getBaseUrl())
                && config.getTemperature() == null
                && config.getMaxTokens() == null
                && config.getTopP() == null
                && config.getFrequencyPenalty() == null
                && config.getPresencePenalty() == null
                && configuredFallbacks(config).isEmpty();
    }

    /** 填了模型名的备选 Provider（前端没填完的空行不落库） */
    private static List<CreateAgentDTO.FallbackProviderDTO> configuredFallbacks(CreateAgentDTO.LlmConfigDTO config) {
        if (config.getFallbackProviders() == null) {
            return List.of();
        }
        return config.getFallbackProviders().stream()
                .filter(fallback -> fallback != null && StringUtils.hasText(fallback.getModelName()))
                .toList();
    }

    /**
     * 同步 Agent 的知识库挂载（diff：新增 mount、移除 unmount）
     */
    private void syncKnowledgeBases(Long agentId, List<Long> desiredKbIds) {
        List<Long> currentIds = knowledgeBaseService.getAgentKnowledgeBaseIds(agentId);
        Set<Long> currentSet = new HashSet<>(currentIds);
        Set<Long> desiredSet = new HashSet<>(desiredKbIds);

        // 新增挂载
        for (Long kbId : desiredSet) {
            if (!currentSet.contains(kbId)) {
                try {
                    knowledgeBaseService.mountKnowledgeBase(agentId, kbId);
                } catch (Exception e) {
                    log.warn("挂载知识库失败 agentId={}, kbId={}: {}", agentId, kbId, e.getMessage());
                }
            }
        }
        // 移除挂载
        for (Long kbId : currentSet) {
            if (!desiredSet.contains(kbId)) {
                try {
                    knowledgeBaseService.unmountKnowledgeBase(agentId, kbId);
                } catch (Exception e) {
                    log.warn("卸载知识库失败 agentId={}, kbId={}: {}", agentId, kbId, e.getMessage());
                }
            }
        }
    }

    /**
     * Agent → AgentVO（含 apiKey 脱敏）
     */
    private AgentVO toVO(Agent agent) {
        AgentVO vo = new AgentVO();
        BeanUtils.copyProperties(agent, vo);
        maskApiKeyInLlmConfig(vo);
        return vo;
    }

    /**
     * DTO → Agent 领域模型转换
     *
     * <p>处理类型差异：DTO 的 tools 是 List<String>、llmConfig 是对象，
     * Agent 领域模型的 tools/llmConfig 是 String（逗号分隔 / JSON 字符串），用于 DB 存储。
     */
    private Agent toDomain(CreateAgentDTO dto) {
        Agent agent = new Agent();
        agent.setAgentName(dto.getAgentName());
        agent.setAgentType(dto.getAgentType());
        agent.setDescription(dto.getDescription());

        // tools: List<String> → 逗号分隔 String
        if (dto.getTools() != null && !dto.getTools().isEmpty()) {
            agent.setTools(String.join(",", dto.getTools()));
        }

        // llmConfig: 对象 → JSON 字符串；空对象（什么都没填）= 没有专属配置，运行时用全局默认
        CreateAgentDTO.LlmConfigDTO llmConfig = dto.getLlmConfig();
        if (llmConfig != null && !isBlankConfig(llmConfig)) {
            llmConfig.setFallbackProviders(configuredFallbacks(llmConfig));
            try {
                agent.setLlmConfig(objectMapper.writeValueAsString(llmConfig));
            } catch (Exception e) {
                log.warn("序列化 llmConfig 失败: {}", e.getMessage());
            }
        }

        // 透传 Per-Agent 限流/并发配置
        agent.setRateLimit(dto.getRateLimit());
        agent.setMaxConcurrent(dto.getMaxConcurrent());

        // 透传子 Agent 配置（MultiAgent 模式）
        if (dto.getSubAgents() != null) {
            agent.setSubAgents(dto.getSubAgents());
        }

        return agent;
    }

    /**
     * 脱敏 VO 中的 llmConfig JSON(移除 apiKey 明文；备选 Provider 的 Key 逐个脱敏)
     *
     * <p>前端编辑时如需修改 apiKey 会重新输入; 不输入则保留原值（由 {@link #keepSavedApiKeys} 在更新时补回）。
     */
    private void maskApiKeyInLlmConfig(AgentVO vo) {
        String llmConfig = vo.getLlmConfig();
        if (llmConfig == null || llmConfig.isBlank()) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> config = objectMapper.readValue(llmConfig, Map.class);
            boolean masked = false;
            if (config.containsKey("apiKey")) {
                config.put("apiKey", null); // 返回 null，前端显示空(不回显明文)
                masked = true;
            }
            if (config.get("fallbackProviders") instanceof List<?> fallbacks) {
                for (Object fallback : fallbacks) {
                    if (fallback instanceof java.util.Map<?, ?> provider && provider.get("apiKey") != null) {
                        @SuppressWarnings("unchecked")
                        java.util.Map<String, Object> mutable = (java.util.Map<String, Object>) provider;
                        mutable.put("apiKey", null);
                        masked = true;
                    }
                }
            }
            if (masked) {
                vo.setLlmConfig(objectMapper.writeValueAsString(config));
            }
        } catch (Exception e) {
            log.debug("llmConfig 非 JSON 格式，跳过脱敏: {}", e.getMessage());
        }
    }

    /**
     * 删除 Agent
     */
    @Audit(module = "agent", action = "DELETE", description = "删除Agent")
    @Operation(summary = "删除 Agent")
    @DeleteMapping("/{id}")
    @RequirePermission("agent:delete")
    public R<Void> deleteAgent(@PathVariable("id") Long id) {
        log.info("删除 Agent: id={}", id);
        agentService.deleteAgent(id);
        return R.success();
    }

    /**
     * 获取 Agent 详情
     */
    @Operation(summary = "获取 Agent 详情")
    @GetMapping("/{id}")
    public R<AgentVO> getAgent(@PathVariable("id") Long id) {
        log.info("查询 Agent: id={}", id);

        Agent agent = agentService.getAgentById(id);

        AgentVO vo = toVO(agent);
        vo.setKnowledgeBaseIds(knowledgeBaseService.getAgentKnowledgeBaseIds(id));

        return R.success(vo);
    }

    /**
     * 分页查询 Agent 列表
     */
    @Operation(summary = "分页查询 Agent 列表")
    @GetMapping
    public R<PageResult<AgentVO>> pageAgents(
            @RequestParam(required = false) String agentName,
            @RequestParam(required = false) String agentType,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "10") @Min(1) Integer pageSize) {
        log.info("分页查询 Agent: name={}, type={}, pageNum={}, pageSize={}",
                agentName, agentType, pageNum, pageSize);

        PageResult<Agent> pageResult = agentService.pageAgents(agentName, agentType, pageNum, pageSize);

        // 转换为 VO
        PageResult<AgentVO> voPageResult = new PageResult<>();
        voPageResult.setPageNum(pageResult.getPageNum());
        voPageResult.setPageSize(pageResult.getPageSize());
        voPageResult.setTotal(pageResult.getTotal());
        voPageResult.setPages(pageResult.getPages());

        // 转换列表
        java.util.List<AgentVO> voList = pageResult.getList().stream()
                .map(agent -> {
                    AgentVO vo = new AgentVO();
                    BeanUtils.copyProperties(agent, vo);
                    return vo;
                })
                .collect(java.util.stream.Collectors.toList());

        voPageResult.setList(voList);

        return R.success(voPageResult);
    }

    /**
     * 执行 Agent
     *
     * <p>请求体可带 {@code sessionMode}（PLAN/BUILD/YOLO），不传按 BUILD：非只读工具需要用户确认。
     *
     * @param conversationId 会话 UUID（可选，传入则启用多轮上下文）
     */
    @Audit(module = "agent", action = "EXECUTE", description = "执行Agent")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "同步执行 Agent")
    @PostMapping("/{id}/execute")
    public R<String> executeAgent(
            @PathVariable("id") Long id,
            @RequestBody java.util.Map<String, String> body,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        String task = body.get("task");
        String conversationId = body.get("conversationId");
        String sessionMode = body.get("sessionMode");
        log.info("执行 Agent: id={}, task={}, conversationId={}, sessionMode={}",
                id, task, conversationId, sessionMode);

        if (task == null || task.trim().isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_TASK_EMPTY);
        }
        idempotencyGuard.acquireOrThrow("agent:execute", idempotencyKey);

        String result = agentService.executeAgentForResult(id, task, conversationId, consoleSessionMode(sessionMode)).getResult();

        return R.success(result);
    }

    /**
     * 提交 Agent 异步任务
     */
    @Audit(module = "agent", action = "EXECUTE_ASYNC", description = "异步执行Agent")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "提交 Agent 异步任务")
    @PostMapping("/{id}/execute/async")
    public R<AgentTaskVO> submitAgentTask(
            @PathVariable("id") Long id,
            @Valid @RequestBody AgentTaskRequestDTO dto,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        log.info("提交 Agent 异步任务: agentId={}, task={}", id, dto.getTask());
        idempotencyGuard.acquireOrThrow("agent:execute:async", idempotencyKey);
        AgentTaskDO task = agentTaskService.submitTask(id, dto);
        return R.success(toTaskVO(task));
    }

    /**
     * 查询 Agent 异步任务详情
     */
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "查询 Agent 异步任务详情")
    @GetMapping("/tasks/{taskUuid}")
    public R<AgentTaskVO> getAgentTask(@PathVariable("taskUuid") String taskUuid) {
        AgentTaskDO task = agentTaskService.getTask(taskUuid);
        return R.success(toTaskVO(task));
    }

    /**
     * 异步任务 SSE 进度推送
     *
     * <p>连接后实时接收任务状态变更事件（QUEUED → RUNNING → COMPLETED/FAILED/CANCELLED）。
     * 若任务已结束（sink 已清理），则立即返回当前 DB 状态后关闭连接。
     */
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "异步任务 SSE 进度推送")
    @GetMapping(value = "/tasks/{taskUuid}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Map<String, Object>>> streamAgentTask(
            @PathVariable("taskUuid") String taskUuid) {
        log.info("SSE 订阅异步任务进度: taskUuid={}", taskUuid);

        return agentTaskService.streamTaskProgress(taskUuid)
                .map(event -> ServerSentEvent.<Map<String, Object>>builder()
                        .event((String) event.getOrDefault("status", "UPDATE"))
                        .data(event)
                        .build());
    }

    /**
     * 分页查询异步任务列表
     */
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "分页查询异步任务列表")
    @GetMapping("/tasks")
    public R<PageResult<AgentTaskVO>> pageAgentTasks(
            @RequestParam(required = false) Long agentId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "10") @Min(1) Integer pageSize) {
        log.info("分页查询异步任务: agentId={}, status={}, pageNum={}, pageSize={}", agentId, status, pageNum, pageSize);

        PageResult<AgentTaskDO> pageResult = agentTaskService.pageTasks(agentId, status, pageNum, pageSize);

        PageResult<AgentTaskVO> voPageResult = new PageResult<>();
        voPageResult.setPageNum(pageResult.getPageNum());
        voPageResult.setPageSize(pageResult.getPageSize());
        voPageResult.setTotal(pageResult.getTotal());
        voPageResult.setPages(pageResult.getPages());
        voPageResult.setList(pageResult.getList().stream()
                .map(this::toTaskVO)
                .collect(java.util.stream.Collectors.toList()));

        return R.success(voPageResult);
    }

    /**
     * 取消异步任务
     */
    @Audit(module = "agent", action = "UPDATE", description = "取消异步任务")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "取消异步任务")
    @PostMapping("/tasks/{taskUuid}/cancel")
    public R<AgentTaskVO> cancelAgentTask(@PathVariable("taskUuid") String taskUuid) {
        log.info("取消异步任务: taskUuid={}", taskUuid);
        AgentTaskDO task = agentTaskService.cancelTask(taskUuid);
        return R.success(toTaskVO(task));
    }

    /**
     * 续跑预检（C5）：能不能续、从哪次 Run 续、需不需要显式授权结果未知的工具调用
     */
    @RequirePermission("agent:task-resume")
    @Operation(summary = "续跑预检：任务能不能续跑、要不要显式授权")
    @GetMapping("/tasks/{taskUuid}/resume")
    public R<io.lumina.agent.api.vo.TaskResumePreviewVO> previewTaskResume(@PathVariable("taskUuid") String taskUuid) {
        log.info("续跑预检: taskUuid={}", taskUuid);
        return R.success(agentTaskResumeService.preview(taskUuid));
    }

    /**
     * 续跑被中断的异步任务（C5）：从事件日志还原的上下文继续，结果未知的工具调用默认不重放
     */
    @Audit(module = "agent", action = "UPDATE", description = "续跑异步任务")
    @RequirePermission("agent:task-resume")
    @Operation(summary = "续跑被中断的异步任务")
    @PostMapping("/tasks/{taskUuid}/resume")
    public R<AgentTaskVO> resumeAgentTask(@PathVariable("taskUuid") String taskUuid,
                                          @RequestBody(required = false) io.lumina.agent.api.dto.TaskResumeRequestDTO dto) {
        log.info("续跑异步任务: taskUuid={}, allowRetryUnknown={}", taskUuid,
                dto != null ? dto.getAllowRetryUnknown() : null);
        AgentTaskDO task = agentTaskResumeService.resume(taskUuid, dto);
        return R.success(toTaskVO(task));
    }

    /**
     * 大输入分治批次：确定性拆分 → 隔离上下文子任务并发执行 → 合并
     */
    @Audit(module = "agent", action = "EXECUTE_ASYNC", description = "提交分治批次任务")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "提交分治批次任务（大输入 fan-out，返回父任务）")
    @PostMapping("/{id}/execute/batch")
    public R<AgentTaskVO> submitBatchTask(@PathVariable("id") Long id,
                                          @Valid @RequestBody io.lumina.agent.api.dto.BatchTaskDTO dto) {
        dto.setAgentId(id);
        AgentTaskDO parent = agentTaskBatchService.submitBatch(dto);
        return R.success(toTaskVO(parent));
    }

    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "查询分治批次子任务（按分片序号升序）")
    @GetMapping("/tasks/{taskUuid}/batch")
    public R<List<AgentTaskVO>> listBatchChildren(@PathVariable("taskUuid") String taskUuid) {
        return R.success(agentTaskBatchService.listChildren(taskUuid).stream().map(this::toTaskVO).toList());
    }

    @Audit(module = "agent", action = "UPDATE", description = "取消分治批次")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "取消分治批次（父任务 + 未终态子任务）")
    @PostMapping("/tasks/{taskUuid}/batch/cancel")
    public R<AgentTaskVO> cancelBatchTask(@PathVariable("taskUuid") String taskUuid) {
        return R.success(toTaskVO(agentTaskBatchService.cancelBatch(taskUuid)));
    }

    @Audit(module = "agent_template", action = "CREATE", description = "导出角色包")
    @Operation(summary = "导出角色包 zip（Agent 定义 + 可选全部启用技能，密钥自动剥离）")
    @RequirePermission("share:list")
    @GetMapping("/{id}/export-bundle")
    public org.springframework.http.ResponseEntity<byte[]> exportBundle(
            @PathVariable("id") Long id,
            @RequestParam(defaultValue = "true") boolean includeSkills) {
        byte[] zip = agentTemplateService.exportBundle(id, includeSkills);
        return AgentTemplateController.zipResponse(zip, "lumina-bundle.zip");
    }

    /**
     * 多模态执行 Agent（文本 + 图片）
     *
     * <p>图片需先通过 POST /api/v1/files/upload 上传，获取 fileUuid 后传入。
     * 可带 {@code sessionMode}，不传按 BUILD。
     *
     * @param dto 请求体（task + fileUuids + conversationId + sessionMode）
     */
    @Audit(module = "agent", action = "EXECUTE_MULTIMODAL", description = "多模态执行Agent")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "多模态执行 Agent（文本+图片）")
    @PostMapping("/{id}/execute/multimodal")
    public R<String> executeAgentMultimodal(
            @PathVariable("id") Long id,
            @Valid @RequestBody MultimodalRequestDTO dto,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        log.info("多模态执行 Agent: id={}, task={}, fileCount={}, conversationId={}, sessionMode={}",
                id, dto.getTask(), dto.getFileUuids() != null ? dto.getFileUuids().size() : 0,
                dto.getConversationId(), dto.getSessionMode());
        idempotencyGuard.acquireOrThrow("agent:execute", idempotencyKey);

        String result = agentService
                .executeAgentMultimodalForResult(id, dto.getTask(), dto.getFileUuids(), dto.getConversationId(),
                        consoleSessionMode(dto.getSessionMode()))
                .getResult();
        return R.success(result);
    }

    /**
     * 流式执行 Agent（SSE，逐片段返回，用于打字机效果）
     *
     * <p>每个 SSE 事件的 event 字段为片段类型（REASONING_CHUNK/ACTING_CHUNK/FINAL/ERROR），
     * data 字段为 {@link StreamChunk} JSON。
     *
     * @param conversationId 会话 UUID（可选，传入则启用多轮上下文）
     * @param sessionMode    会话模式（可选，不传按 BUILD：非只读工具需要用户确认）
     */
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "流式执行 Agent（SSE 打字机效果）")
    @PostMapping(value = "/{id}/execute/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<StreamChunk>> executeAgentStream(
            @PathVariable("id") Long id,
            @RequestParam String task,
            @RequestParam(required = false) String conversationId,
            @RequestParam(required = false, name = "sessionMode") String sessionMode,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        log.info("流式执行 Agent: id={}, task={}, conversationId={}, sessionMode={}",
                id, task, conversationId, sessionMode);

        if (task == null || task.trim().isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_TASK_EMPTY);
        }
        idempotencyGuard.acquireOrThrow("agent:execute", idempotencyKey);

        return agentService.executeAgentStream(id, task, conversationId, consoleSessionMode(sessionMode))
                .map(chunk -> ServerSentEvent.<StreamChunk>builder()
                        .id(String.valueOf(System.nanoTime()))
                        .event(chunk.type())
                        .data(chunk)
                        .build());
    }

    /**
     * 流式多模态执行 Agent（SSE，文本 + 图片，逐片段返回）
     *
     * <p>请求体为 JSON（task + fileUuids + conversationId + sessionMode），响应为 SSE 流；
     * 不带 sessionMode 时按 BUILD。
     *
     * @param dto 请求体（task + fileUuids + conversationId + sessionMode）
     */
    @Audit(module = "agent", action = "EXECUTE_MULTIMODAL_STREAM", description = "流式多模态执行Agent")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "流式多模态执行 Agent（SSE）")
    @PostMapping(value = "/{id}/execute/multimodal/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<StreamChunk>> executeAgentMultimodalStream(
            @PathVariable("id") Long id,
            @Valid @RequestBody MultimodalRequestDTO dto,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        log.info("流式多模态执行 Agent: id={}, task={}, fileCount={}, conversationId={}",
                id, dto.getTask(), dto.getFileUuids() != null ? dto.getFileUuids().size() : 0, dto.getConversationId());
        idempotencyGuard.acquireOrThrow("agent:execute", idempotencyKey);

        return agentService.executeAgentMultimodalStream(id, dto.getTask(), dto.getFileUuids(),
                dto.getConversationId(), consoleSessionMode(dto.getSessionMode()))
                .map(chunk -> ServerSentEvent.<StreamChunk>builder()
                        .id(String.valueOf(System.nanoTime()))
                        .event(chunk.type())
                        .data(chunk)
                        .build());
    }

    /**
     * 对话端点（自动会话管理）
     *
     * <p>前端不需要手动管理 conversationId。传入 message + 可选 conversationId：
     * <ul>
     *   <li>无 conversationId → 自动创建新会话，返回中带 conversationId</li>
     *   <li>有 conversationId → 续聊，自动加载历史上下文</li>
     * </ul>
     *
     * @param id    Agent ID
     * @param body  请求体（message + 可选 conversationId）
     * @return 对话回复 + conversationId
     */
    @Audit(module = "agent", action = "CHAT", description = "对话")
    @RequirePermission({"agent:execute", "agent:list"})
    @Operation(summary = "对话（自动会话管理，无需手动管理 conversationId）")
    @PostMapping("/{id}/chat")
    public R<java.util.Map<String, String>> chat(
            @PathVariable("id") Long id,
            @RequestBody java.util.Map<String, String> body,
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
        String message = body.get("message");
        String conversationId = body.get("conversationId");
        String sessionMode = body.get("sessionMode");

        if (message == null || message.trim().isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_TASK_EMPTY);
        }
        // 幂等护栏放在创建会话之前：重复的请求不能再建出一个空会话
        idempotencyGuard.acquireOrThrow("agent:chat", idempotencyKey);

        // 无 conversationId → 自动创建新会话
        if (conversationId == null || conversationId.isBlank()) {
            ConversationDO conv = conversationService.createConversation(id, null);
            conversationId = conv.getConversationUuid();
            log.info("自动创建会话: agentId={}, conversationId={}", id, conversationId);
        }

        log.info("对话: agentId={}, conversationId={}, sessionMode={}", id, conversationId, sessionMode);

        // 执行 Agent
        String reply = agentService
                .executeAgentForResult(id, message, conversationId, consoleSessionMode(sessionMode)).getResult();

        return R.success(java.util.Map.of(
                "conversationId", conversationId,
                "reply", reply != null ? reply : ""
        ));
    }

    /**
     * 控制台（有人在环）的默认会话模式（B1 批次 4）：未指定 sessionMode 时按 BUILD 处理，
     * 非只读工具需要用户确认。
     *
     * <p>只用于控制台的执行端点。异步任务、OpenAI 兼容、A2A、工作流等非交互入口不传会话模式，
     * 保持为空，不进入默认确认——这些入口没有人在环，确认无人可答只会按拒绝处理。
     */
    static final String CONSOLE_DEFAULT_SESSION_MODE = "BUILD";

    /** 控制台请求里的会话模式：传了用传的（归一化与 YOLO 降级在服务层），没传默认 BUILD */
    static String consoleSessionMode(String requested) {
        return StringUtils.hasText(requested) ? requested : CONSOLE_DEFAULT_SESSION_MODE;
    }

    private AgentTaskVO toTaskVO(AgentTaskDO task) {
        AgentTaskVO vo = new AgentTaskVO();
        BeanUtils.copyProperties(task, vo);
        return vo;
    }
}
