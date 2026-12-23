package io.lumina.base.api.controller;

import io.lumina.base.api.dto.audit.AuditLogQuery;
import io.lumina.base.api.vo.AuditLogVO;
import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.service.AuditLogService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.common.util.CsvWriter;
import io.lumina.framework.audit.AuditModules;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import jakarta.validation.Valid;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 审计日志 Controller
 *
 * <p>提供审计日志分页查询、模块目录与 CSV 导出。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@Slf4j
@Validated
@RestController
@RequestMapping("/api/v1/audit-logs")
@Tag(name = "审计日志", description = "审计日志分页查询、模块目录与 CSV 导出")
public class AuditLogController {

    /** CSV 时间列格式（ISO，无时区后缀，按服务器时区） */
    private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** CSV 表头（机器可读，顺序即列顺序） */
    static final String[] CSV_HEADER = {
            "audit_id", "tenant_id", "create_time", "user_id", "username", "agent_id",
            "module", "action", "status", "target_type", "target_id", "description",
            "request_method", "request_url", "request_ip", "duration_ms",
            "trace_uuid", "conversation_uuid", "error_msg"};

    private final AuditLogService auditLogService;

    /** 导出行数上限（超过则只导出最近的 N 行，响应头 X-Export-Truncated=true） */
    private final long exportMaxRows;

    public AuditLogController(AuditLogService auditLogService,
                              @Value("${lumina.audit.export.max-rows:100000}") long exportMaxRows) {
        this.auditLogService = auditLogService;
        this.exportMaxRows = exportMaxRows;
    }

    /**
     * 分页查询审计日志
     *
     * <p>权限码用菜单权限 {@code system:audit}（V25 定义）。此前标注的 {@code system:audit:list}
     * 在权限表里不存在，除超级管理员外无人能被授予；这个端点在 /api/v1/base/** 之外，
     * v3.15 之前从未被校验，扩大拦截范围后必须换成真实存在的权限码。
     *
     * @param query 查询条件（module / modules / action / userId / username / agentId / status /
     *              startTime / endTime / traceUuid / conversationUuid / aiEvent / 分页）
     */
    @GetMapping
    @RequirePermission("system:audit")
    @Operation(summary = "分页查询审计日志")
    public R<PageResult<AuditLogVO>> list(@Valid AuditLogQuery query) {
        PageResult<AuditLogDO> pageResult = auditLogService.listAuditLogs(query);
        List<AuditLogVO> voList = pageResult.getList().stream()
                .map(this::toVO)
                .toList();
        return R.success(PageResult.of(voList, pageResult.getTotal(), pageResult.getPageNum(), pageResult.getPageSize()));
    }

    /**
     * 模块目录：审计页的模块下拉与"仅 AI 事件"视图以此为准
     */
    @GetMapping("/modules")
    @RequirePermission("system:audit")
    @Operation(summary = "审计模块目录")
    public R<List<Map<String, Object>>> modules() {
        return R.success(AuditModules.ALL.stream()
                .map(module -> Map.<String, Object>of("module", module.code(), "aiEvent", module.aiEvent()))
                .toList());
    }

    /**
     * 导出审计日志 CSV
     *
     * <p>流式写出（键集分页逐批读取，不在内存里拼全量）；UTF-8 BOM 开头；公式起始字符已做防护。
     * 行数超过 {@code lumina.audit.export.max-rows} 时只导出最近的 N 行，
     * 响应头 {@code X-Export-Truncated=true}、{@code X-Export-Total} 为符合条件的总行数。
     * 导出本身是一条审计（{@code audit_log / EXPORT}）。权限单独授予（{@code system:audit:export}），
     * 不随审计菜单自动获得。
     *
     * @param query 查询条件（分页参数忽略）
     */
    @GetMapping("/export")
    @RequirePermission("system:audit:export")
    @Audit(module = "audit_log", action = "EXPORT", description = "导出审计日志")
    @Operation(summary = "导出审计日志 CSV")
    public ResponseEntity<StreamingResponseBody> export(@Valid AuditLogQuery query) {
        long total = auditLogService.countAuditLogs(query);
        boolean truncated = total > exportMaxRows;
        log.info("导出审计日志: total={}, maxRows={}, truncated={}, modules={}, aiEvent={}",
                total, exportMaxRows, truncated, query.getModules(), query.getAiEvent());

        // 响应体在 Servlet 异步线程上写出，那里没有请求线程的登录上下文：在请求线程快照、在写出线程恢复
        LoginContext context = BaseContext.current();
        StreamingResponseBody body = out -> {
            BaseContext.setCurrent(context);
            try {
                try (CsvWriter csv = new CsvWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
                    csv.writeHeader(CSV_HEADER);
                    auditLogService.exportAuditLogs(query, exportMaxRows, rows -> {
                        try {
                            for (AuditLogDO row : rows) {
                                csv.writeRow(toRow(row));
                            }
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } finally {
                BaseContext.clear();
            }
        };

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"audit_logs_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".csv\"")
                .header("X-Export-Total", String.valueOf(total))
                .header("X-Export-Max-Rows", String.valueOf(exportMaxRows))
                .header("X-Export-Truncated", String.valueOf(truncated))
                .body(body);
    }

    /** 一行 CSV，顺序与 {@link #CSV_HEADER} 一致 */
    static Object[] toRow(AuditLogDO row) {
        return new Object[]{
                row.getAuditId(),
                row.getTenantId(),
                row.getCreateTime() != null ? row.getCreateTime().format(CSV_TIME) : null,
                row.getUserId(),
                row.getUsername(),
                row.getAgentId(),
                row.getModule(),
                row.getAction(),
                row.getStatus(),
                row.getTargetType(),
                row.getTargetId(),
                row.getDescription(),
                row.getRequestMethod(),
                row.getRequestUrl(),
                row.getRequestIp(),
                row.getDurationMs(),
                row.getTraceUuid(),
                row.getConversationUuid(),
                row.getErrorMsg()};
    }

    private AuditLogVO toVO(AuditLogDO auditLogDO) {
        AuditLogVO vo = new AuditLogVO();
        BeanUtils.copyProperties(auditLogDO, vo);
        return vo;
    }
}
