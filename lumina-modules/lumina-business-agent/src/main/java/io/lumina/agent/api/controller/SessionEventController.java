package io.lumina.agent.api.controller;

import io.lumina.agent.api.vo.SessionContextVO;
import io.lumina.agent.api.vo.SessionEventVO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.service.SessionJournalService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 会话事件日志 Controller（只读：写入发生在执行过程中）
 *
 * <p>Turn ID：异步任务 = 任务 UUID；交互式执行 = 首个 Run 的 Trace UUID（推理链页可直接用 traceUuid 查）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@RestController
@RequirePermission("agent:trace")
@RequestMapping("/api/v1/agents/session-events")
@RequiredArgsConstructor
@Validated
@Tag(name = "会话事件日志", description = "模型可见上下文的 append-only 事件轨迹（回看与续跑前确认）")
public class SessionEventController {

    private final SessionJournalService sessionJournalService;

    @GetMapping("/runs")
    @Operation(summary = "查询一个 Turn 下的全部 Run")
    public R<List<SessionRunVO>> listRuns(@RequestParam @NotBlank @Size(max = 64) String turnId) {
        return R.success(sessionJournalService.listRuns(turnId));
    }

    @GetMapping
    @Operation(summary = "查询一个 Run 的全部事件")
    public R<List<SessionEventVO>> listEvents(@RequestParam @NotBlank @Size(max = 64) String runId) {
        return R.success(sessionJournalService.listEvents(runId));
    }

    @GetMapping("/context")
    @Operation(summary = "还原一个 Turn 的模型可见上下文（含补出的工具结果与缺口说明）")
    public R<SessionContextVO> project(@RequestParam @NotBlank @Size(max = 64) String turnId) {
        return R.success(sessionJournalService.project(turnId));
    }
}
