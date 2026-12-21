package io.lumina.agent.tool.security;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.common.core.BaseContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

/**
 * 非只读确认拦截器（B1 批次 4：交互入口的默认确认规则）
 *
 * <p>只对"有人在环"的调用要求确认。判定顺序：
 * <ol>
 *   <li>{@code ask-non-readonly} 关闭 → 弃权（回退到按名单确认的旧策略）</li>
 *   <li>会话模式为空（OpenAI 兼容、A2A、异步任务、工作流等非交互入口）→
 *       {@code external-ask-non-readonly} 开启时非只读转确认，否则弃权</li>
 *   <li>会话模式为 PLAN → 弃权（非只读调用已被 {@link SessionModeInterceptor} 拒绝）</li>
 *   <li>可证明只读（{@link ReadOnlyToolClassifier#isProvablyReadOnly}）→ 弃权</li>
 *   <li>其余 → <b>ASK</b>，由管线经 {@link ToolApprovalPort} 请求 allow-once（fail-closed）</li>
 * </ol>
 *
 * <p>本拦截器只产出 ASK，不产出 DENY：YOLO 模式下它同样给出 ASK，由管线在审批步
 * 按会话模式跳过——"谁能用 YOLO"由业务层在归一化会话模式时校验，不在这一层重复。
 * 只读判定异常时按非只读处理（fail-closed：多一次确认，而不是漏掉确认）。
 *
 * <p>顺序：排在 {@link SessionModeInterceptor} 之后，保证 PLAN 的阻断理由先于确认出现
 * （PLAN 下不应先弹确认再被拒绝）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class NonReadOnlyApprovalInterceptor implements ToolExecutionInterceptor {

    /** 转人工确认的理由（进入确认卡与通知正文） */
    static final String ASK_REASON = "该操作会修改数据或对外发起请求，执行前需要确认";

    private final LuminaAgentProperties agentProperties;
    private final ReadOnlyToolClassifier readOnlyClassifier;

    public NonReadOnlyApprovalInterceptor(LuminaAgentProperties agentProperties,
                                          ReadOnlyToolClassifier readOnlyClassifier) {
        this.agentProperties = agentProperties;
        this.readOnlyClassifier = readOnlyClassifier;
    }

    @Override
    public int getOrder() {
        // 会话模式拦截器（HIGHEST_PRECEDENCE + 10）之后
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    @Override
    public ToolDecision beforeExecute(ToolExecutionContext context) {
        LuminaAgentProperties.SecurityConfig security = agentProperties.getTool().getSecurity();
        if (!security.isAskNonReadOnly()) {
            return ToolDecision.CONTINUE;
        }
        String mode = BaseContext.getSessionMode();
        boolean interactive = "PLAN".equals(mode) || "BUILD".equals(mode) || "YOLO".equals(mode);
        if (!interactive) {
            if (!security.isExternalAskNonReadOnly()) {
                return ToolDecision.CONTINUE;
            }
        } else if ("PLAN".equals(mode)) {
            return ToolDecision.CONTINUE;
        }
        if (isProvablyReadOnly(context)) {
            return ToolDecision.CONTINUE;
        }
        log.info("非只读工具调用转人工确认: tool={}, conversationId={}, sessionMode={}",
                context.getToolName(), context.getConversationId(), mode);
        return ToolDecision.ask(ASK_REASON);
    }

    private boolean isProvablyReadOnly(ToolExecutionContext context) {
        if (readOnlyClassifier == null) {
            return false;
        }
        try {
            return readOnlyClassifier.isProvablyReadOnly(context);
        } catch (Exception e) {
            log.warn("只读判定异常，按非只读处理（fail-closed）: tool={}, error={}",
                    context.getToolName(), e.getMessage());
            return false;
        }
    }
}
