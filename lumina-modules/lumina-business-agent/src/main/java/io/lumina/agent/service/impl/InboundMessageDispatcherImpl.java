package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import io.lumina.agent.channel.ChannelCrypto;
import io.lumina.agent.channel.ChannelSendException;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.config.InboundChannelProperties;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.ChannelBindingService;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.agent.service.InboundMessageDispatcher;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.event.AuditEvent;
import io.lumina.framework.cache.RedisCacheManager;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 入站消息调度器实现
 *
 * <p>处理顺序（在通道线程池上）：
 * <ol>
 *   <li>以通道租户建立匿名上下文（PUBLIC 角色、无权限）——后续所有查询都带租户</li>
 *   <li>按 通道 + 平台用户 限频</li>
 *   <li>指令：绑定 / 解绑 / 新对话 / 帮助（不进 Agent）</li>
 *   <li>解析发送者身份：已绑定 → 以其 Lumina 账号执行；未绑定 → 通道允许时匿名（强制 PLAN），
 *       否则回复绑定指引</li>
 *   <li>会话映射：同一发送者的一轮对话；超时或属主变更后新开一轮</li>
 *   <li>{@code executeAgentStream} 取最终回答，按平台上限分片主动回复</li>
 * </ol>
 *
 * <p>安全约束：未绑定用户一律 PLAN 会话模式（非只读工具被构造性阻断）；只取 FINAL / ERROR 分片，
 * 推理过程与工具结果不下发到 IM。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
public class InboundMessageDispatcherImpl implements InboundMessageDispatcher {

    static final String SEEN_KEY_PREFIX = "lumina:channel:seen:";

    static final String RATE_KEY_PREFIX = "lumina:channel:rate:";

    static final String METRIC_MESSAGE = "agent.channel.message";

    static final String METRIC_LATENCY = "agent.channel.process";

    static final String AUDIT_MODULE = "inbound_channel";

    static final String ANONYMOUS_ROLE = "PUBLIC";

    /** 审计表 username 列宽 50 */
    static final int MAX_AUDIT_USERNAME = 50;

    static final Duration EXECUTION_TIMEOUT = Duration.ofMinutes(10);

    static final Pattern BIND = Pattern.compile("^(?:绑定|bind)\\s*[:：]?\\s*([A-Za-z0-9\\-]{3,24})$",
            Pattern.CASE_INSENSITIVE);

    static final Pattern UNBIND = Pattern.compile("^(?:解绑|unbind)$", Pattern.CASE_INSENSITIVE);

    static final Pattern RESET = Pattern.compile("^(?:新对话|重新开始|重置|reset|new|clear)$", Pattern.CASE_INSENSITIVE);

    static final Pattern HELP = Pattern.compile("^(?:帮助|help|菜单|\\?|？)$", Pattern.CASE_INSENSITIVE);

    static final String TRAILING_PUNCTUATION = "[。.!！?？~～\\s]+$";

    static final String BUSY_TEXT = "当前消息较多，正在排队处理，请稍后重试。";

    static final String RATE_TEXT = "消息过于频繁，请稍后再试。";

    static final String ERROR_TEXT = "处理失败，请稍后再试。";

    static final String EMPTY_ANSWER_TEXT = "（没有产生回复）";

    static final String APPROVAL_TEXT = "⏳ 这一步需要审批，已提交审批人在 Lumina 管理台处理；批准后会继续回复。";

    private static final int MAX_AUDIT_ERROR = 500;

    private final InboundChannelProperties properties;

    private final RedisCacheManager redisCacheManager;

    private final ChannelBindingService bindingService;

    private final ChannelConversationService conversationService;

    private final AgentService agentService;

    private final Executor channelExecutor;

    private final ObjectProvider<ApplicationEventPublisher> eventPublisher;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    /** 同一发送者的串行队列尾：新消息接在上一个处理完成之后 */
    private final ConcurrentMap<String, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();

    @Autowired
    public InboundMessageDispatcherImpl(InboundChannelProperties properties,
                                        RedisCacheManager redisCacheManager,
                                        ChannelBindingService bindingService,
                                        ChannelConversationService conversationService,
                                        AgentService agentService,
                                        @Qualifier("channelExecutor") Executor channelExecutor,
                                        ObjectProvider<ApplicationEventPublisher> eventPublisher,
                                        ObjectProvider<MeterRegistry> meterRegistry) {
        this.properties = properties;
        this.redisCacheManager = redisCacheManager;
        this.bindingService = bindingService;
        this.conversationService = conversationService;
        this.agentService = agentService;
        this.channelExecutor = channelExecutor;
        this.eventPublisher = eventPublisher;
        this.meterRegistry = meterRegistry;
    }

    @Override
    public void dispatch(InboundChannelDO channel, InboundChannel adapter, JsonNode secrets,
                         List<InboundMessage> messages) {
        for (InboundMessage message : messages) {
            if (message.messageId() == null || message.platformUserId() == null || !markSeen(channel, message)) {
                record(channel, "duplicate");
                continue;
            }
            record(channel, "accepted");
            String key = queueKey(channel, message);
            Runnable task = () -> process(channel, adapter, secrets, message);
            CompletableFuture<Void> done = tails.compute(key, (k, previous) ->
                    (previous == null ? CompletableFuture.completedFuture(null) : previous)
                            .handle((ignored, failure) -> null)
                            .thenRunAsync(task, channelExecutor));
            done.whenComplete((ignored, failure) -> {
                tails.remove(key, done);
                if (failure != null) {
                    onQueueFailure(channel, adapter, secrets, message, failure);
                }
            });
        }
    }

    /**
     * 处理一条消息（通道线程池上执行）。包可见以便单测直接调用
     */
    void process(InboundChannelDO channel, InboundChannel adapter, JsonNode secrets, InboundMessage message) {
        long start = System.currentTimeMillis();
        BaseContext.clear();
        LoginContext effective = anonymousContext(channel, message);
        BaseContext.setCurrent(effective);
        String result = "failed";
        String errorMsg = null;
        try {
            bindingService.touchLastSeen(channel, message.platformUserId());
            String text = message.text() == null ? "" : message.text().trim();
            if (text.isEmpty()) {
                result = "ignored";
                return;
            }
            int maxChars = Math.max(1, properties.getMaxMessageChars());
            if (text.length() > maxChars) {
                text = text.substring(0, maxChars) + "…";
            }
            if (!withinRateLimit(channel, adapter, secrets, message)) {
                result = "rate_limited";
                return;
            }

            Command command = Command.parse(text);
            ChannelBindingService.Resolved identity = bindingService.resolve(channel, message.platformUserId());
            if (identity.unavailableReason() != null) {
                result = "rejected";
                reply(adapter, secrets, message, identity.unavailableReason());
                return;
            }
            boolean anonymous = !identity.bound();
            if (!anonymous) {
                // 已绑定：后面的指令与对话都在本人身份下执行（审计归属、会话属主、权限都归到人）
                effective = identity.context();
                BaseContext.setCurrent(effective);
            }
            switch (command.type()) {
                case HELP -> {
                    reply(adapter, secrets, message, helpText());
                    result = "replied";
                    return;
                }
                case BIND -> {
                    reply(adapter, secrets, message, bind(channel, command.argument(), message));
                    result = "replied";
                    return;
                }
                case UNBIND -> {
                    if (anonymous) {
                        reply(adapter, secrets, message, "当前尚未绑定 Lumina 账号。");
                    } else {
                        bindingService.unbind(channel, message.platformUserId());
                        reply(adapter, secrets, message, "已解绑，后续消息不再以你的 Lumina 账号身份执行。");
                    }
                    result = "replied";
                    return;
                }
                default -> {
                    // 普通对话 / 新对话：继续往下
                }
            }
            if (anonymous && !channel.allowsUnbound()) {
                result = "rejected";
                reply(adapter, secrets, message, bindInstructions(channel));
                return;
            }
            if (command.type() == CommandType.RESET) {
                conversationService.reset(channel, message);
                reply(adapter, secrets, message, "已开始新的对话。");
                result = "replied";
                return;
            }
            converse(channel, adapter, secrets, message, text, anonymous);
            result = "replied";
        } catch (BusinessException e) {
            errorMsg = e.getMessage();
            result = "rejected";
            replySafely(adapter, secrets, message, friendly(e));
        } catch (Exception e) {
            errorMsg = e.getMessage();
            log.error("IM 消息处理失败: channelId={}, messageId={}", channel.getId(), message.messageId(), e);
            replySafely(adapter, secrets, message, ERROR_TEXT);
        } finally {
            long elapsed = System.currentTimeMillis() - start;
            audit(channel, effective, result, errorMsg, elapsed);
            BaseContext.clear();
            record(channel, result);
            MeterRegistry registry = meterRegistry.getIfAvailable();
            if (registry != null) {
                registry.timer(METRIC_LATENCY, "type", channel.getChannelType()).record(Duration.ofMillis(elapsed));
            }
        }
    }

    /**
     * 一轮对话：解析 / 新建会话 → 流式执行并只收集最终回答 → 回复
     */
    private void converse(InboundChannelDO channel, InboundChannel adapter, JsonNode secrets,
                          InboundMessage message, String text, boolean anonymous) {
        ChannelConversationService.Round round = conversationService.resolve(channel, message);
        if (round.fresh() && !message.groupChat() && StringUtils.hasText(channel.getWelcomeMessage())) {
            reply(adapter, secrets, message, channel.getWelcomeMessage());
        }
        // 未绑定一律 PLAN：非只读工具被构造性阻断，不存在 IM 里的匿名审批
        String mode = anonymous ? InboundChannelDO.ANONYMOUS_SESSION_MODE : channel.getSessionMode();
        StringBuilder answer = new StringBuilder();
        AtomicBoolean approvalNotified = new AtomicBoolean(false);
        Flux<StreamChunk> stream = agentService.executeAgentStream(
                channel.getAgentId(), text, round.conversationUuid(), mode);
        stream.doOnNext(chunk -> {
            String type = chunk.type();
            if (StreamEventType.FINAL.equals(type) || StreamEventType.AGENT_RESULT.equals(type)
                    || StreamEventType.ERROR.equals(type)) {
                answer.append(chunk.content() == null ? "" : chunk.content());
            } else if (StreamEventType.TOOL_APPROVAL_REQUIRED.equals(type)
                    && approvalNotified.compareAndSet(false, true)) {
                // BUILD 模式下工具等待审批：告诉用户不是卡住了
                replySafely(adapter, secrets, message, APPROVAL_TEXT);
            }
        }).blockLast(EXECUTION_TIMEOUT);
        conversationService.markActive(round.conversationUuid());
        String reply = answer.toString().trim();
        reply(adapter, secrets, message, reply.isEmpty() ? EMPTY_ANSWER_TEXT : reply);
    }

    private String bind(InboundChannelDO channel, String code, InboundMessage message) {
        return switch (bindingService.bind(channel, code, message.platformUserId(), message.platformUserName())) {
            case BOUND -> "✅ 已绑定 Lumina 账号，后续消息将以你的身份执行。发送「帮助」查看用法。";
            case INVALID -> "绑定码无效或已过期，请在 Lumina 重新获取。";
            case LOCKED -> "绑定尝试次数过多，请稍后再试。";
        };
    }

    private void onQueueFailure(InboundChannelDO channel, InboundChannel adapter, JsonNode secrets,
                                InboundMessage message, Throwable failure) {
        if (causedByRejection(failure)) {
            // 线程池已满：不占回调线程，直接告诉用户稍后重试
            log.warn("通道线程池已满，消息被拒绝: channelId={}", channel.getId());
            record(channel, "busy");
            replySafely(adapter, secrets, message, BUSY_TEXT);
            return;
        }
        log.error("IM 消息入队失败: channelId={}, messageId={}", channel.getId(), message.messageId(), failure);
        record(channel, "failed");
    }

    private static boolean causedByRejection(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RejectedExecutionException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** 去重：平台重试同一条消息（同 messageId）在窗口内只处理一次 */
    private boolean markSeen(InboundChannelDO channel, InboundMessage message) {
        String key = SEEN_KEY_PREFIX + channel.getId() + ":" + ChannelCrypto.sha256Hex(message.messageId());
        return redisCacheManager.setIfAbsent(key, "1", Duration.ofSeconds(Math.max(60, properties.getSeenTtlSeconds())));
    }

    /**
     * 通道 + 平台用户每分钟限频。超限的消息直接丢弃；只在刚好超限的那一条回一次提示，
     * 避免被刷时回复也跟着刷屏
     */
    private boolean withinRateLimit(InboundChannelDO channel, InboundChannel adapter, JsonNode secrets,
                                    InboundMessage message) {
        int limit = properties.getRateLimitPerMinute();
        if (limit <= 0) {
            return true;
        }
        String key = RATE_KEY_PREFIX + channel.getId() + ":" + ChannelCrypto.sha256Hex(message.platformUserId());
        long count = redisCacheManager.incrementAndGetWithExpire(key, Duration.ofMinutes(1));
        if (count <= limit) {
            return true;
        }
        if (count == limit + 1L) {
            log.warn("IM 消息限频: channelId={}, count={}, limit={}", channel.getId(), count, limit);
            replySafely(adapter, secrets, message, RATE_TEXT);
        }
        return false;
    }

    /** 分片回复；发送失败只记日志与指标，不重试（平台侧重试会造成重复回复） */
    private void reply(InboundChannel adapter, JsonNode secrets, InboundMessage message, String text) {
        List<String> chunks = split(text, adapter.maxMessageChars());
        for (int i = 0; i < chunks.size(); i++) {
            try {
                adapter.send(secrets, message, chunks.get(i));
            } catch (ChannelSendException e) {
                log.warn("IM 回复发送失败: type={}, messageId={}, part={}/{}: {}",
                        adapter.type(), message.messageId(), i + 1, chunks.size(), e.getMessage());
                MeterRegistry registry = meterRegistry.getIfAvailable();
                if (registry != null) {
                    registry.counter(METRIC_MESSAGE, "type", adapter.type(), "result", "send_failed").increment();
                }
                return;
            }
        }
    }

    /** 异常路径上的提示：回复本身再失败也不能把异常抛回线程池 */
    private void replySafely(InboundChannel adapter, JsonNode secrets, InboundMessage message, String text) {
        try {
            reply(adapter, secrets, message, text);
        } catch (RuntimeException e) {
            log.warn("IM 提示消息发送失败: type={}, messageId={}: {}",
                    adapter.type(), message.messageId(), e.getMessage());
        }
    }

    /** 按平台上限分片，优先在换行处切 */
    static List<String> split(String text, int maxChars) {
        String normalized = text == null ? "" : text.replace("\r\n", "\n");
        int limit = Math.max(200, maxChars);
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < normalized.length()) {
            int end = Math.min(normalized.length(), start + limit);
            if (end < normalized.length()) {
                int lineBreak = normalized.lastIndexOf('\n', end);
                if (lineBreak > start + limit / 2) {
                    end = lineBreak;
                }
            }
            String chunk = normalized.substring(start, end);
            if (!chunk.isBlank()) {
                chunks.add(chunk);
            }
            start = Math.max(end, start + 1);
        }
        return chunks.isEmpty() ? List.of("") : chunks;
    }

    /** 业务拒绝换算成给 IM 用户看的话（不暴露内部细节） */
    static String friendly(BusinessException e) {
        ErrorCode code = e.getErrorCode();
        if (code == ErrorCode.AGENT_RATE_LIMITED || code == ErrorCode.AGENT_CONCURRENT_LIMITED) {
            return "Agent 当前繁忙，请稍后再试。";
        }
        if (code == ErrorCode.BUDGET_EXCEEDED) {
            return "该 Agent 的预算已用完，请联系管理员。";
        }
        if (code == ErrorCode.AGENT_NOT_ACTIVE || code == ErrorCode.AGENT_DRAFT
                || code == ErrorCode.AGENT_SUSPENDED || code == ErrorCode.AGENT_RETIRED) {
            return "该 Agent 暂不可用，请联系管理员。";
        }
        if (code == ErrorCode.INTERNAL_ERROR || code == ErrorCode.SERVICE_UNAVAILABLE) {
            return ERROR_TEXT;
        }
        return StringUtils.hasText(e.getMessage()) ? e.getMessage() : ERROR_TEXT;
    }

    static String bindInstructions(InboundChannelDO channel) {
        return "这个机器人需要绑定 Lumina 账号后才能对话：\n"
                + "1. 登录 Lumina，在个人菜单「IM 账号绑定」里选择「" + channel.getName() + "」，获取绑定码；\n"
                + "2. 回到这里发送：绑定 XXXX-XXXX\n"
                + "绑定码 10 分钟内有效，只能使用一次。";
    }

    static String helpText() {
        return "我可以这样用：\n"
                + "• 直接发消息：和我对话\n"
                + "• 新对话：清空上下文，重新开始\n"
                + "• 绑定 XXXX-XXXX：绑定 Lumina 账号（权限、会话与审计归到本人）\n"
                + "• 解绑：解除绑定\n"
                + "• 帮助：显示本说明";
    }

    /** 匿名上下文：通道租户 + 无用户身份 + PUBLIC 角色 */
    static LoginContext anonymousContext(InboundChannelDO channel, InboundMessage message) {
        String prefix = "channel#" + channel.getId() + ":";
        String sender = message.platformUserId() == null ? "" : message.platformUserId();
        int room = MAX_AUDIT_USERNAME - prefix.length();
        if (sender.length() > room) {
            sender = sender.substring(0, Math.max(1, room - 1)) + "…";
        }
        return new LoginContext(channel.getTenantId(), null, prefix + sender,
                new String[]{ANONYMOUS_ROLE}, new String[0]);
    }

    private String queueKey(InboundChannelDO channel, InboundMessage message) {
        return channel.getId() + ":" + ChannelCrypto.sha256Hex(
                message.platformUserId() + "\n" + (message.chatId() == null ? "" : message.chatId()));
    }

    /** 审计只记"谁通过哪个通道发了消息、结果如何"，不记消息内容 */
    private void audit(InboundChannelDO channel, LoginContext effective, String result, String errorMsg, long elapsed) {
        ApplicationEventPublisher publisher = eventPublisher.getIfAvailable();
        if (publisher == null) {
            return;
        }
        try {
            publisher.publishEvent(AuditEvent.builder()
                    .module(AUDIT_MODULE)
                    .action("EXECUTE")
                    .description("IM 消息处理 " + channel.getChannelType() + " " + result)
                    .targetType("InboundChannel")
                    .targetId(String.valueOf(channel.getId()))
                    .success(!"failed".equals(result) && !"rejected".equals(result))
                    .errorMsg(errorMsg == null ? null : abbreviate(errorMsg, MAX_AUDIT_ERROR))
                    .durationMs(elapsed)
                    .tenantId(channel.getTenantId())
                    .userId(effective.userId())
                    .username(effective.username())
                    .agentId(channel.getAgentId())
                    .requestMethod("IM")
                    .build());
        } catch (Exception e) {
            log.warn("IM 消息审计事件发布失败: {}", e.getMessage());
        }
    }

    private void record(InboundChannelDO channel, String result) {
        MeterRegistry registry = meterRegistry.getIfAvailable();
        if (registry != null) {
            registry.counter(METRIC_MESSAGE, "type", channel.getChannelType(), "result", result).increment();
        }
    }

    private static String abbreviate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    enum CommandType {
        CHAT,
        BIND,
        UNBIND,
        RESET,
        HELP
    }

    record Command(CommandType type, String argument) {

        static final Command CHAT = new Command(CommandType.CHAT, null);

        /** 指令识别忽略大小写与句尾标点；其余一律当普通对话 */
        static Command parse(String text) {
            String trimmed = text.trim();
            Command command = match(trimmed);
            if (command != null) {
                return command;
            }
            String stripped = trimmed.replaceAll(TRAILING_PUNCTUATION, "");
            command = match(stripped);
            return command != null ? command : CHAT;
        }

        private static Command match(String candidate) {
            Matcher matcher = BIND.matcher(candidate);
            if (matcher.matches()) {
                return new Command(CommandType.BIND, matcher.group(1));
            }
            if (UNBIND.matcher(candidate).matches()) {
                return new Command(CommandType.UNBIND, null);
            }
            if (RESET.matcher(candidate).matches()) {
                return new Command(CommandType.RESET, null);
            }
            if (HELP.matcher(candidate).matches()) {
                return new Command(CommandType.HELP, null);
            }
            return null;
        }
    }
}
