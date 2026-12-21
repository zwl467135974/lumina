package io.lumina.base.api.controller;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.base.api.vo.AuditLogVO;
import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.service.AuditLogService;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Min;

import java.util.List;

/**
 * 审计日志 Controller
 *
 * <p>提供审计日志分页查询接口。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@Slf4j
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/audit-logs")
@Tag(name = "审计日志", description = "审计日志分页查询接口")
public class AuditLogController {

    private final AuditLogService auditLogService;

    /**
     * 分页查询审计日志
     *
     * <p>权限码用菜单权限 {@code system:audit}（V25 定义）。此前标注的 {@code system:audit:list}
     * 在权限表里不存在，除超级管理员外无人能被授予；这个端点在 /api/v1/base/** 之外，
     * v3.15 之前从未被校验，扩大拦截范围后必须换成真实存在的权限码。
     *
     * @param module   业务模块（可选）
     * @param action   操作类型（可选）
     * @param userId   操作人 ID（可选）
     * @param pageNum  页码
     * @param pageSize 每页数量
     */
    @GetMapping
    @RequirePermission("system:audit")
    public R<PageResult<AuditLogVO>> list(
            @RequestParam(required = false) String module,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Long agentId,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "20") @Min(1) Integer pageSize) {
        PageResult<AuditLogDO> pageResult = auditLogService.listAuditLogs(module, action, userId, agentId,
                pageNum, pageSize);
        List<AuditLogVO> voList = pageResult.getList().stream()
                .map(this::toVO)
                .toList();
        return R.success(PageResult.of(voList, pageResult.getTotal(), pageResult.getPageNum(), pageResult.getPageSize()));
    }

    private AuditLogVO toVO(AuditLogDO auditLogDO) {
        AuditLogVO vo = new AuditLogVO();
        BeanUtils.copyProperties(auditLogDO, vo);
        return vo;
    }
}
