package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.PublicChatRequestDTO;
import io.lumina.agent.api.vo.PublicShareVO;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.service.PublicShareService;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/**
 * 公开分享访问 Controller（匿名，凭分享 token）
 *
 * <p>不加 {@code @RequirePermission}：访问控制由 token 本身承担（服务层校验存在/启用/未过期/
 * 租户可用/Agent 启用），执行强制 PLAN 会话模式并按分享 + IP 限频；白名单在
 * {@code lumina.whitelist.paths} 中配置 {@code /api/v1/public/shares/**}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "公开分享访问", description = "凭分享 token 匿名访问的公开对话页 / embed 接口")
@RestController
@RequestMapping("/api/v1/public/shares")
@Validated
@RequiredArgsConstructor
public class PublicShareController {

    /** 响应头：本次对话的会话 UUID（首轮自动创建后返回，后续请求带上即可多轮上下文） */
    public static final String CONVERSATION_ID_HEADER = "X-Conversation-Id";

    private final PublicShareService publicShareService;

    @Operation(summary = "公开分享展示信息")
    @GetMapping("/{token}")
    public R<PublicShareVO> info(@PathVariable("token") String token) {
        return R.success(publicShareService.getPublicInfo(token));
    }

    @Audit(module = "agent_share", action = "EXECUTE", description = "公开分享对话")
    @Operation(summary = "公开分享对话（SSE，仅返回最终回答/错误）")
    @PostMapping(value = "/{token}/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<StreamChunk>> chat(@PathVariable("token") String token,
                                                   @Valid @RequestBody PublicChatRequestDTO dto,
                                                   HttpServletRequest request,
                                                   HttpServletResponse response) {
        String clientIp = resolveClientIp(request);
        PublicShareService.PublicShareChatResult result = publicShareService.chat(token, dto, clientIp);
        response.setHeader(CONVERSATION_ID_HEADER, result.conversationId());
        log.info("公开分享对话: shareTokenPrefix={}, conversationId={}",
                token.length() > 8 ? token.substring(0, 8) + "..." : token, result.conversationId());
        return result.chunks().map(chunk -> ServerSentEvent.<StreamChunk>builder()
                .id(String.valueOf(System.nanoTime()))
                .event(chunk.type())
                .data(chunk)
                .build());
    }

    /**
     * 提取访客 IP（网关 / 反向代理优先取 X-Forwarded-For 首跳）
     */
    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            String first = forwarded.split(",")[0].trim();
            if (StringUtils.hasText(first)) {
                return first;
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (StringUtils.hasText(realIp)) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
