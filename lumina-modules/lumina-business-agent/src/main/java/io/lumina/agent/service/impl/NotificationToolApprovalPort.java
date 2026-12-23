package io.lumina.agent.service.impl;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.service.ConversationStreamBridge;
import io.lumina.agent.service.ToolApprovalRegistry;
import io.lumina.agent.service.ToolApprovalService;
import io.lumina.agent.tool.security.ToolApprovalPort;
import io.lumina.agent.tool.security.ToolExecutionContext;
import io.lumina.agent.tool.security.ToolParamsPreview;
import io.lumina.agent.util.JsonUtils;
import io.lumina.common.core.BaseContext;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.event.NotificationEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 通知渠道的工具审批端口（allow-once，fail-closed）
 *
 * <p>流程：登记待审批记录（本实例等待方 + Redis）→ 向审批人发送通知（站内/企微）→
 * 等待决定端点回填结果 → 超时/异常/中断/无接收人一律按拒绝（fail-closed）。
 * 审批人默认为发起调用的用户，可通过
 * {@code lumina.agent.tool.security.approver-user-ids} 指定审批人列表。
 *
 * <p>等待方式（v3.15.0）：同实例上的决定经等待方立即返回；其他实例上的决定
 * 每 {@value #POLL_INTERVAL_MS} 毫秒查一次 Redis。等待发生在工具适配器的前置段，
 * 不占用工具执行超时。
 *
 * <p>可观测：每次请求按结果记 {@value #APPROVAL_COUNTER} 与
 * {@value #APPROVAL_WAIT_TIMER}，结束时输出结构化日志。
 *
 * @author Lumina Team
 * @since 3.11.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationToolApprovalPort implements ToolApprovalPort {

    /** 指标名：审批请求计数（标签：name=工具名，outcome=结果） */
    static final String APPROVAL_COUNTER = "tool.approval.total";

    /** 指标名：审批等待时长（标签：outcome=结果） */
    static final String APPROVAL_WAIT_TIMER = "tool.approval.wait.duration";

    /** 结果：批准 */
    static final String OUTCOME_APPROVED = "approved";

    /** 结果：拒绝 */
    static final String OUTCOME_REJECTED = "rejected";

    /** 结果：到截止时间无人决定 */
    static final String OUTCOME_TIMEOUT = "timeout";

    /** 结果：通道不可用（无接收人、登记失败、记录丢失、等待异常、流被取消） */
    static final String OUTCOME_UNAVAILABLE = "unavailable";

    /** 跨实例决定的轮询间隔（毫秒）——Redis 封装没有发布订阅能力 */
    static final long POLL_INTERVAL_MS = 1000L;

    /** 通知的关联资源类型：前端据此渲染"批准 / 拒绝"按钮 */
    static final String REF_TYPE_TOOL_APPROVAL = "TOOL_APPROVAL";

    /** 通知分类 */
    static final String NOTIFICATION_CATEGORY = "SYSTEM";

    /** 通知正文里的参数摘要上限（完整预览在审批记录里） */
    static final int PREVIEW_MAX_CHARS = 200;

    private final NotificationEventPublisher publisher;
    private final ToolApprovalRegistry registry;
    private final ToolApprovalService approvalService;
    private final LuminaAgentProperties agentProperties;
    /** 可选依赖：无指标环境（纯单元测试）下为空 */
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    /**
     * 会话流桥接：有会话时把审批事件并入对话流（聊天里的确认卡）。
     * 可选依赖——纯单元测试里没有这个 Bean，审批本身不依赖它
     */
    @Autowired(required = false)
    private ConversationStreamBridge conversationStreamBridge;

    /**
     * 审批台账：留痕 + 生命周期审计。可选依赖——纯单元测试里没有这个 Bean，审批本身不依赖它
     */
    @Autowired(required = false)
    private io.lumina.agent.service.ToolApprovalLedger approvalLedger;

    @Override
    public boolean requestApproval(ToolExecutionContext context, String reason) {
        long start = System.currentTimeMillis();
        Verdict verdict = awaitDecision(context, reason);
        long waitedMs = System.currentTimeMillis() - start;
        log.info("工具审批结束: approvalId={}, tool={}, conversationId={}, requester={}, outcome={}, waitedMs={}",
                verdict.approvalId(), context.getToolName(), context.getConversationId(), context.getUserId(),
                verdict.outcome(), waitedMs);
        recordOutcome(context, verdict.outcome(), waitedMs);
        if (verdict.cardDelivered()) {
            publishToConversation(context, resultEvent(context, verdict, waitedMs));
        }
        return verdict.approved();
    }

    /**
     * 登记并等待决定，返回审批 ID 与结果；任何异常路径都落为"未获批准"的结果
     */
    private Verdict awaitDecision(ToolExecutionContext context, String reason) {
        LuminaAgentProperties.SecurityConfig security = agentProperties.getTool().getSecurity();

        List<Long> approvers = security.getApproverUserIds();
        boolean approversConfigured = approvers != null && !approvers.isEmpty();
        Long requesterId = context.getUserId();
        // 未配置审批人：通知发起人自己确认。配置了审批人：通知审批人，并另给发起人发一条知会
        List<Long> receivers = approversConfigured ? approvers
                : (requesterId != null ? List.of(requesterId) : List.of());
        if (receivers.isEmpty()) {
            log.warn("工具审批无可用接收人，按拒绝处理（fail-closed）: tool={}", context.getToolName());
            return new Verdict("-", OUTCOME_UNAVAILABLE, null);
        }

        String approvalId = UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        ToolApprovalRecord record = new ToolApprovalRecord();
        record.setApprovalId(approvalId);
        record.setTenantId(context.getTenantId());
        record.setRequesterUserId(context.getUserId());
        record.setConversationId(context.getConversationId());
        record.setAgentId(context.getAgentId());
        record.setTraceUuid(context.getTraceUuid());
        record.setToolName(context.getToolName());
        record.setCategory(context.getCategory());
        record.setReason(reason);
        record.setParamsPreview(ToolParamsPreview.of(context.getParamsJson()));
        record.setStatus(ToolApprovalStatusEnum.PENDING.name());
        record.setCreatedAt(now);
        record.setExpiresAt(now + TimeUnit.SECONDS.toMillis(security.getApprovalTimeoutSeconds()));

        // 先登记本实例等待方再落 Redis：同实例上的决定不会早于等待方登记而丢失
        CompletableFuture<Boolean> verdict = registry.await(approvalId);
        if (!registry.create(record, ToolApprovalRegistry.ttlFor(security.getApprovalTimeoutSeconds()))) {
            registry.discard(approvalId);
            return new Verdict(approvalId, OUTCOME_UNAVAILABLE, null);
        }
        // 台账与审计：审批已发起（Redis 记录是等待期间的权威状态，台账负责留痕）
        if (approvalLedger != null) {
            approvalLedger.created(record);
        }

        // 有会话的入口（控制台对话）：把"需要确认"并入对话流，前端渲染确认卡。
        // 结果事件只在卡片发出之后才会发，前端不会收到没有对应卡片的 RESULT
        boolean cardDelivered = publishToConversation(context, requiredEvent(context, record, security));

        // 通知正文面向用户：说清是什么、为什么、还剩多久。决定在界面上完成（通知里的按钮、聊天里的确认卡）
        String conversation = context.getConversationId() != null ? context.getConversationId() : "-";
        String content = "原因：" + reason
                + "\n参数：" + abbreviate(record.getParamsPreview(), PREVIEW_MAX_CHARS)
                + "\n会话：" + conversation
                + "\n请在 " + security.getApprovalTimeoutSeconds() + " 秒内确认，超时按拒绝处理。";
        for (Long userId : receivers) {
            publish(userId, "工具调用确认：" + context.getToolName(), content, "WARN",
                    approvalId, context.getTenantId());
        }
        if (approversConfigured && requesterId != null && !approvers.contains(requesterId)) {
            publish(requesterId, "你发起的工具调用等待确认：" + context.getToolName(),
                    "已通知审批人，确认后工具将继续执行。\n原因：" + reason + "\n会话：" + conversation,
                    "INFO", approvalId, context.getTenantId());
        }

        try {
            while (System.currentTimeMillis() < record.getExpiresAt()) {
                long remaining = record.getExpiresAt() - System.currentTimeMillis();
                try {
                    // 同实例上的决定：立即返回
                    boolean approved = verdict.get(Math.min(POLL_INTERVAL_MS, remaining), TimeUnit.MILLISECONDS);
                    return new Verdict(approvalId, approved ? OUTCOME_APPROVED : OUTCOME_REJECTED,
                            decidedByOf(approvalId), cardDelivered);
                } catch (TimeoutException polling) {
                    // 到点仍无结果：查 Redis，看是否已被其他实例决定
                    ToolApprovalRecord latest = registry.find(approvalId);
                    if (latest == null) {
                        log.warn("审批记录丢失，按拒绝处理（fail-closed）: tool={}, approvalId={}",
                                context.getToolName(), approvalId);
                        return new Verdict(approvalId, OUTCOME_UNAVAILABLE, null, cardDelivered);
                    }
                    if (!latest.isPending()) {
                        log.info("工具审批由其他实例处理: tool={}, approvalId={}, status={}",
                                context.getToolName(), approvalId, latest.getStatus());
                        return new Verdict(approvalId,
                                ToolApprovalStatusEnum.APPROVED.name().equals(latest.getStatus())
                                        ? OUTCOME_APPROVED : OUTCOME_REJECTED,
                                latest.getDecidedBy(), cardDelivered);
                    }
                }
            }
            approvalService.settleExpired(approvalId);
            log.warn("工具审批超时（{}s），按拒绝处理: tool={}, approvalId={}",
                    security.getApprovalTimeoutSeconds(), context.getToolName(), approvalId);
            return new Verdict(approvalId, OUTCOME_TIMEOUT, null, cardDelivered);
        } catch (InterruptedException e) {
            // 流被取消导致等待被中断：先结算记录，再恢复中断标志（带中断标志发 Redis 命令会直接失败）
            approvalService.settleExpired(approvalId);
            Thread.currentThread().interrupt();
            log.warn("工具审批等待被中断，按拒绝处理: tool={}, approvalId={}", context.getToolName(), approvalId);
            return new Verdict(approvalId, OUTCOME_UNAVAILABLE, null, cardDelivered);
        } catch (Exception e) {
            log.warn("工具审批等待异常，按拒绝处理: tool={}, approvalId={}, error={}",
                    context.getToolName(), approvalId, e.getMessage());
            return new Verdict(approvalId, OUTCOME_UNAVAILABLE, null, cardDelivered);
        } finally {
            registry.discard(approvalId);
        }
    }

    /**
     * 同实例上的决定只带回"批准与否"，决定人需要回读一次记录；读不到时留空，不影响结果
     */
    private Long decidedByOf(String approvalId) {
        try {
            ToolApprovalRecord latest = registry.find(approvalId);
            return latest != null ? latest.getDecidedBy() : null;
        } catch (Exception e) {
            log.debug("回读审批决定人失败（不影响结果）: approvalId={}, error={}", approvalId, e.getMessage());
            return null;
        }
    }

    /**
     * 把审批事件并入发起调用的会话流；没有会话、没有打开中的流或发布失败都只是"没送达"
     */
    private boolean publishToConversation(ToolExecutionContext context, StreamChunk event) {
        if (conversationStreamBridge == null || context.getConversationId() == null) {
            return false;
        }
        try {
            boolean delivered = conversationStreamBridge.publish(context.getConversationId(), event);
            log.debug("审批事件{}会话流: type={}, conversationId={}",
                    delivered ? "已并入" : "未并入", event.type(), context.getConversationId());
            return delivered;
        } catch (Exception e) {
            log.debug("审批事件并入会话流失败（不影响审批）: conversationId={}, error={}",
                    context.getConversationId(), e.getMessage());
            return false;
        }
    }

    /** 事件载荷：需要确认（字段与前端 ToolApprovalRequiredEvent 对应） */
    static StreamChunk requiredEvent(ToolExecutionContext context, ToolApprovalRecord record,
                                     LuminaAgentProperties.SecurityConfig security) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalId", record.getApprovalId());
        payload.put("toolName", record.getToolName());
        payload.put("category", record.getCategory());
        payload.put("paramsPreview", record.getParamsPreview());
        payload.put("reason", record.getReason());
        payload.put("timeoutSeconds", security.getApprovalTimeoutSeconds());
        payload.put("expiresAt", record.getExpiresAt());
        payload.put("requestedBy", record.getRequesterUserId());
        // 与决定端点同一条规则（ToolApprovalService.canDecide）：按钮只在看这个流的人真能决定时才显示。
        // 事件在发起调用的线程上产出，所以这里的当前用户就是发起人；配置了审批人时发起人无权自批
        payload.put("canDecide", ToolApprovalService.canDecide(record.getRequesterUserId(),
                security.getApproverUserIds(), context.getUserId(),
                BaseContext.hasPermission(ToolApprovalService.APPROVAL_PERMISSION)));
        return toJsonEvent(StreamEventType.TOOL_APPROVAL_REQUIRED, payload);
    }

    /** 事件载荷：审批结果 */
    static StreamChunk resultEvent(ToolExecutionContext context, Verdict verdict, long waitedMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalId", verdict.approvalId());
        payload.put("toolName", context.getToolName());
        payload.put("outcome", verdict.outcome().toUpperCase(java.util.Locale.ROOT));
        payload.put("decidedBy", verdict.decidedBy());
        payload.put("waitedMs", waitedMs);
        return toJsonEvent(StreamEventType.TOOL_APPROVAL_RESULT, payload);
    }

    private static StreamChunk toJsonEvent(String type, Map<String, Object> payload) {
        try {
            return new StreamChunk(type, JsonUtils.OBJECT_MAPPER.writeValueAsString(payload), false);
        } catch (Exception e) {
            throw new IllegalStateException("审批事件序列化失败: " + type, e);
        }
    }

    /**
     * 发送一条审批通知；单条失败不影响其他接收人和等待
     */
    private void publish(Long userId, String title, String content, String severity,
                         String approvalId, Long tenantId) {
        try {
            publisher.publish(new NotificationEvent(userId, NOTIFICATION_CATEGORY, title, content,
                    severity, REF_TYPE_TOOL_APPROVAL, approvalId, tenantId));
        } catch (Exception e) {
            log.warn("审批通知发送失败: userId={}, error={}", userId, e.getMessage());
        }
    }

    /** 截断到指定长度；为空时返回占位符 */
    private static String abbreviate(String text, int max) {
        if (text == null || text.isEmpty()) {
            return "-";
        }
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    /**
     * 记录指标（注册前判空；指标故障不影响审批结果）
     */
    private void recordOutcome(ToolExecutionContext context, String outcome, long waitedMs) {
        if (meterRegistryProvider == null) {
            return;
        }
        try {
            MeterRegistry meterRegistry = meterRegistryProvider.getIfAvailable();
            if (meterRegistry == null) {
                return;
            }
            meterRegistry.counter(APPROVAL_COUNTER, "name", context.getToolName(), "outcome", outcome).increment();
            meterRegistry.timer(APPROVAL_WAIT_TIMER, "outcome", outcome).record(Duration.ofMillis(waitedMs));
        } catch (Exception e) {
            log.debug("审批指标记录失败（不影响审批结果）: {}", e.getMessage());
        }
    }

    /**
     * 一次审批请求的结果：审批 ID、四种结果之一，以及决定人（超时 / 不可用时为空）
     */
    private record Verdict(String approvalId, String outcome, Long decidedBy, boolean cardDelivered) {

        Verdict(String approvalId, String outcome, Long decidedBy) {
            this(approvalId, outcome, decidedBy, false);
        }

        boolean approved() {
            return OUTCOME_APPROVED.equals(outcome);
        }
    }
}
