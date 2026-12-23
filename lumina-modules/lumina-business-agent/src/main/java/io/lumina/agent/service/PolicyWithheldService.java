package io.lumina.agent.service;

import io.lumina.agent.api.vo.PolicyWithheldVO;
import io.lumina.agent.policy.PolicyContext;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.common.core.PageResult;

import java.util.List;

/**
 * 策略扣留复核（D6 suppressOutput）：被扣留的完整响应待复核，通过后属主可按复核单号取回原文
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface PolicyWithheldService {

    /**
     * 运行时：记一条待复核的扣留（返回复核单号）
     *
     * @param rule    命中的扣留规则
     * @param content 被扣留的完整响应原文（超长截断存档）
     * @param ctx     执行上下文
     */
    String record(PolicyRule rule, String content, PolicyContext ctx);

    /** 复核列表（不含原文，带短预览） */
    PageResult<PolicyWithheldVO> page(String status, int pageNum, int pageSize);

    /** 复核详情（含原文；需要复核权限，由 Controller 的注解把关） */
    PolicyWithheldVO detail(String reviewId);

    /**
     * 复核决定：PENDING → APPROVED / REJECTED（先到先得；已处理过的报冲突）
     */
    PolicyWithheldVO decide(String reviewId, boolean approved, String comment);

    /** 属主看自己的扣留记录（复核通过后才带原文） */
    List<PolicyWithheldVO> mine(int limit);

    /**
     * 按复核单号取原文：复核人随时可取；属主只在复核通过后
     */
    PolicyWithheldVO content(String reviewId);
}
