package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.api.vo.PolicyWithheldVO;
import io.lumina.agent.infrastructure.entity.PolicyWithheldDO;
import io.lumina.agent.infrastructure.mapper.PolicyWithheldMapper;
import io.lumina.agent.policy.PolicyContext;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.agent.service.PolicyWithheldService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 策略扣留复核实现（D6 suppressOutput）
 *
 * <p>写入在执行线程上（显式带租户）；读取在请求线程上走租户插件。复核决定用乐观更新
 * （{@code status = 'PENDING'} 才生效），重复决定报冲突。属主取回原文只在复核通过后。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
public class PolicyWithheldServiceImpl implements PolicyWithheldService {

    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_APPROVED = "APPROVED";
    static final String STATUS_REJECTED = "REJECTED";
    static final String REVIEW_PERMISSION = "system:policy:review";
    static final int PREVIEW_CHARS = 120;
    static final String TRUNCATED_SUFFIX = "…（内容超长已截断）";

    private final PolicyWithheldMapper withheldMapper;

    /** 扣留原文的存档上限（超出截断，复核时仍能看到前文） */
    @Value("${lumina.policy.withheld-content-max-chars:20000}")
    private int maxContentChars = 20000;

    @Override
    public String record(PolicyRule rule, String content, PolicyContext ctx) {
        String reviewId = UUID.randomUUID().toString();
        PolicyWithheldDO row = new PolicyWithheldDO();
        row.setTenantId(BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L);
        row.setReviewId(reviewId);
        row.setAgentId(ctx != null ? ctx.agentId() : null);
        row.setConversationUuid(ctx != null ? ctx.conversationUuid() : null);
        row.setUserId(ctx != null && ctx.userId() != null ? ctx.userId() : BaseContext.getUserId());
        row.setTraceUuid(ctx != null && ctx.traceUuid() != null ? ctx.traceUuid() : BaseContext.getTraceUuid());
        row.setRuleId(rule != null ? rule.getId() : null);
        row.setRuleName(rule != null ? rule.getName() : null);
        row.setReason(rule != null ? "命中扣留规则「" + rule.getName() + "」" : "命中扣留规则");
        row.setContent(truncate(content));
        row.setStatus(STATUS_PENDING);
        withheldMapper.insertWithheld(row);
        log.info("响应被策略扣留，等待复核: reviewId={}, rule={}, agentId={}", reviewId,
                rule != null ? rule.getName() : null, ctx != null ? ctx.agentId() : null);
        return reviewId;
    }

    @Override
    public PageResult<PolicyWithheldVO> page(String status, int pageNum, int pageSize) {
        LambdaQueryWrapper<PolicyWithheldDO> wrapper = Wrappers.<PolicyWithheldDO>lambdaQuery();
        if (StringUtils.hasText(status)) {
            wrapper.eq(PolicyWithheldDO::getStatus, status.trim().toUpperCase());
        }
        wrapper.orderByDesc(PolicyWithheldDO::getCreateTime).orderByDesc(PolicyWithheldDO::getId);
        Page<PolicyWithheldDO> page = withheldMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        PageResult<PolicyWithheldVO> result = new PageResult<>();
        result.setPageNum(pageNum);
        result.setPageSize(pageSize);
        result.setTotal(page.getTotal());
        result.setPages((int) page.getPages());
        result.setList(page.getRecords().stream().map(row -> toVO(row, false)).toList());
        return result;
    }

    @Override
    public PolicyWithheldVO detail(String reviewId) {
        return toVO(require(reviewId), true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PolicyWithheldVO decide(String reviewId, boolean approved, String comment) {
        PolicyWithheldDO existing = require(reviewId);
        String status = approved ? STATUS_APPROVED : STATUS_REJECTED;
        Long tenantId = existing.getTenantId() != null ? existing.getTenantId() : 0L;
        int rows = withheldMapper.decide(reviewId, tenantId, status, BaseContext.getUserId(), comment, LocalDateTime.now());
        if (rows == 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "这条扣留记录已经处理过了");
        }
        log.info("扣留复核完成: reviewId={}, status={}, reviewer={}", reviewId, status, BaseContext.getUserId());
        return toVO(require(reviewId), true);
    }

    @Override
    public List<PolicyWithheldVO> mine(int limit) {
        Long userId = BaseContext.getUserId();
        if (userId == null) {
            return List.of();
        }
        int size = Math.max(1, Math.min(limit, 100));
        List<PolicyWithheldDO> rows = withheldMapper.selectList(Wrappers.<PolicyWithheldDO>lambdaQuery()
                .eq(PolicyWithheldDO::getUserId, userId)
                .orderByDesc(PolicyWithheldDO::getCreateTime).orderByDesc(PolicyWithheldDO::getId)
                .last("LIMIT " + size));
        return rows.stream().map(row -> toVO(row, STATUS_APPROVED.equals(row.getStatus()))).toList();
    }

    @Override
    public PolicyWithheldVO content(String reviewId) {
        PolicyWithheldDO row = require(reviewId);
        Long userId = BaseContext.getUserId();
        boolean owner = userId != null && userId.equals(row.getUserId());
        boolean reviewer = hasPermission(REVIEW_PERMISSION);
        if (!owner && !reviewer) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权查看这条扣留记录");
        }
        if (reviewer) {
            return toVO(row, true);
        }
        if (!STATUS_APPROVED.equals(row.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "这条回复还没有复核通过，原文暂不可查看");
        }
        return toVO(row, true);
    }

    // ==================== 辅助 ====================

    private PolicyWithheldDO require(String reviewId) {
        PolicyWithheldDO row = withheldMapper.selectOne(Wrappers.<PolicyWithheldDO>lambdaQuery()
                .eq(PolicyWithheldDO::getReviewId, reviewId).last("LIMIT 1"));
        if (row == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "扣留记录不存在: " + reviewId);
        }
        return row;
    }

    private static boolean hasPermission(String permission) {
        String[] permissions = BaseContext.getPermissions();
        return permissions != null && Arrays.asList(permissions).contains(permission);
    }

    private String truncate(String content) {
        if (content == null) {
            return null;
        }
        if (maxContentChars <= 0 || content.length() <= maxContentChars) {
            return content;
        }
        int keep = Math.max(0, maxContentChars - TRUNCATED_SUFFIX.length());
        return content.substring(0, keep) + TRUNCATED_SUFFIX;
    }

    private static PolicyWithheldVO toVO(PolicyWithheldDO row, boolean withContent) {
        PolicyWithheldVO vo = new PolicyWithheldVO();
        vo.setReviewId(row.getReviewId());
        vo.setAgentId(row.getAgentId());
        vo.setConversationUuid(row.getConversationUuid());
        vo.setUserId(row.getUserId());
        vo.setTraceUuid(row.getTraceUuid());
        vo.setRuleId(row.getRuleId());
        vo.setRuleName(row.getRuleName());
        vo.setReason(row.getReason());
        vo.setStatus(row.getStatus());
        vo.setReviewerId(row.getReviewerId());
        vo.setReviewComment(row.getReviewComment());
        vo.setDecidedAt(row.getDecidedAt());
        vo.setCreateTime(row.getCreateTime());
        if (row.getContent() != null) {
            vo.setContentPreview(row.getContent().length() > PREVIEW_CHARS
                    ? row.getContent().substring(0, PREVIEW_CHARS) + "…" : row.getContent());
        }
        if (withContent) {
            vo.setContent(row.getContent());
        }
        return vo;
    }
}
