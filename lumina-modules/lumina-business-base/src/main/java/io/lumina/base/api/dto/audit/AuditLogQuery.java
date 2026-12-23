package io.lumina.base.api.dto.audit;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 审计日志查询条件（列表与导出共用）
 *
 * <p>时间范围为左闭右开：{@code [startTime, endTime)}，相邻两段导出不重不漏。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class AuditLogQuery {

    /** 业务模块（单个） */
    private String module;

    /** 业务模块（多个，任意命中） */
    private List<@Size(max = 50) String> modules;

    /** 操作类型 */
    private String action;

    /** 操作人 ID */
    private Long userId;

    /** 操作人用户名（精确匹配） */
    private String username;

    /** Agent ID（按 Agent 归因） */
    private Long agentId;

    /** 结果：1 成功 / 0 失败，空=不限 */
    private Integer status;

    /** 开始时间（含） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime startTime;

    /** 结束时间（不含） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime endTime;

    /** 关联的执行 Trace UUID */
    private String traceUuid;

    /** 关联的会话 UUID */
    private String conversationUuid;

    /** 是否只看 AI 特有事件（见 AuditModules） */
    private Boolean aiEvent;

    /** 页码 */
    @Min(value = 1, message = "页码必须大于0")
    private Integer pageNum = 1;

    /** 每页数量 */
    @Min(value = 1, message = "每页数量必须大于0")
    @Max(value = 200, message = "每页数量不能超过200")
    private Integer pageSize = 20;
}
