package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.CreateInboundChannelDTO;
import io.lumina.agent.api.dto.UpdateInboundChannelDTO;
import io.lumina.agent.api.vo.ChannelConversationVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.api.vo.ChannelVerifyVO;
import io.lumina.agent.api.vo.InboundChannelVO;
import io.lumina.agent.service.InboundChannelService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 入站通道管理 Controller（钉钉 / 企业微信 / 飞书作为对话入口）
 *
 * <p>平台凭据明文只在创建 / 更新请求里出现，日志与审计都不记录请求体，任何响应都不回显。
 * 公开回调在 {@link ChannelCallbackController}；普通用户的自助绑定在 {@link ChannelBindingController}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "入站通道", description = "IM 对话入口管理：创建 / 验证凭据 / 轮换回调地址 / 绑定与会话查看")
@RestController
@RequirePermission("agent:channel")
@RequestMapping("/api/v1/agents/channels")
@Validated
@RequiredArgsConstructor
public class InboundChannelController {

    private final InboundChannelService channelService;

    @Operation(summary = "创建通道（channelType：DINGTALK / WECOM / FEISHU）")
    @PostMapping
    @Audit(module = "inbound_channel", action = "CREATE", description = "创建通道")
    public R<InboundChannelVO> create(@Valid @RequestBody CreateInboundChannelDTO dto) {
        log.info("创建通道: name={}, type={}, agentId={}", dto.getName(), dto.getChannelType(), dto.getAgentId());
        return R.success(channelService.create(dto));
    }

    @Operation(summary = "分页查询通道")
    @GetMapping
    public R<PageResult<InboundChannelVO>> page(
            @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(value = "channelType", required = false) String channelType,
            @RequestParam(value = "enabled", required = false) Boolean enabled) {
        return R.success(channelService.page(pageNum, pageSize, channelType, enabled));
    }

    @Operation(summary = "查询通道详情（不含凭据明文）")
    @GetMapping("/{id}")
    public R<InboundChannelVO> get(@PathVariable("id") Long id) {
        return R.success(channelService.get(id));
    }

    @Operation(summary = "更新通道（secrets 传了就整体替换；类型不可改）")
    @PutMapping("/{id}")
    @Audit(module = "inbound_channel", action = "UPDATE", description = "更新通道", targetIdParam = "id")
    public R<InboundChannelVO> update(@PathVariable("id") Long id, @Valid @RequestBody UpdateInboundChannelDTO dto) {
        log.info("更新通道: id={}, agentId={}, secretsChanged={}", id, dto.getAgentId(), dto.getSecrets() != null);
        return R.success(channelService.update(id, dto));
    }

    @Operation(summary = "删除通道（同时清除其绑定与会话映射）")
    @DeleteMapping("/{id}")
    @Audit(module = "inbound_channel", action = "DELETE", description = "删除通道", targetIdParam = "id")
    public R<Void> delete(@PathVariable("id") Long id) {
        log.info("删除通道: id={}", id);
        channelService.delete(id);
        return R.success();
    }

    @Operation(summary = "轮换回调地址标识（旧地址立即 404，需到平台侧更新回调地址）")
    @PostMapping("/{id}/callback-token/rotate")
    @Audit(module = "inbound_channel", action = "UPDATE", description = "轮换通道回调地址", targetIdParam = "id")
    public R<InboundChannelVO> rotateCallbackToken(@PathVariable("id") Long id) {
        log.info("轮换通道回调地址: id={}", id);
        return R.success(channelService.rotateCallbackToken(id));
    }

    @Operation(summary = "调用平台接口验证凭据可用")
    @PostMapping("/{id}/verify")
    @Audit(module = "inbound_channel", action = "EXECUTE", description = "验证通道凭据", targetIdParam = "id")
    public R<ChannelVerifyVO> verify(@PathVariable("id") Long id) {
        return R.success(channelService.verify(id));
    }

    @Operation(summary = "分页查询通道下的账号绑定")
    @GetMapping("/{id}/identities")
    public R<PageResult<ChannelIdentityVO>> pageIdentities(
            @PathVariable("id") Long id,
            @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return R.success(channelService.pageIdentities(id, pageNum, pageSize));
    }

    @Operation(summary = "解绑某个 IM 用户")
    @DeleteMapping("/{id}/identities/{identityId}")
    @Audit(module = "inbound_channel", action = "DELETE", description = "解绑 IM 用户", targetIdParam = "id")
    public R<Void> unbind(@PathVariable("id") Long id, @PathVariable("identityId") Long identityId) {
        log.info("解绑 IM 用户: channelId={}, identityId={}", id, identityId);
        channelService.unbind(id, identityId);
        return R.success();
    }

    @Operation(summary = "分页查询通道下的会话映射")
    @GetMapping("/{id}/conversations")
    public R<PageResult<ChannelConversationVO>> pageConversations(
            @PathVariable("id") Long id,
            @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return R.success(channelService.pageConversations(id, pageNum, pageSize));
    }
}
