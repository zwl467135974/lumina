package io.lumina.agent.api.controller;

import io.lumina.agent.api.vo.ChannelBindCodeVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.api.vo.ChannelOptionVO;
import io.lumina.agent.service.ChannelBindingService;
import io.lumina.agent.service.InboundChannelService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * IM 账号绑定 Controller（普通用户自助）
 *
 * <p>绑定是把"我自己的 IM 账号"关联到"我自己的 Lumina 账号"，所以不需要通道管理权限，
 * 只要求能使用 Agent（与对话入口同一权限 {@code agent:execute}）。绑定码只能绑到签发人自己。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "IM 账号绑定", description = "普通用户自助绑定 / 解绑 钉钉、企业微信、飞书账号")
@RestController
@RequirePermission("agent:execute")
@RequestMapping("/api/v1/channels/bindings")
@RequiredArgsConstructor
public class ChannelBindingController {

    private final ChannelBindingService bindingService;

    private final InboundChannelService channelService;

    @Operation(summary = "当前租户可绑定的通道（含我是否已绑定）")
    @GetMapping("/options")
    public R<List<ChannelOptionVO>> options() {
        return R.success(channelService.listOptions());
    }

    @Operation(summary = "我的 IM 账号绑定")
    @GetMapping("/mine")
    public R<List<ChannelIdentityVO>> mine() {
        return R.success(bindingService.listMine());
    }

    @Operation(summary = "为当前用户签发一次性绑定码（10 分钟有效，明文只在本次响应出现）")
    @PostMapping("/{channelId}/bind-code")
    @Audit(module = "inbound_channel", action = "CREATE", description = "签发 IM 绑定码", targetIdParam = "channelId")
    public R<ChannelBindCodeVO> issueBindCode(@PathVariable("channelId") Long channelId) {
        // 绑定码明文不进日志
        log.info("签发 IM 绑定码: channelId={}", channelId);
        return R.success(bindingService.issueBindCode(channelId));
    }

    @Operation(summary = "解绑我的一个 IM 账号")
    @DeleteMapping("/{identityId}")
    @Audit(module = "inbound_channel", action = "DELETE", description = "解绑我的 IM 账号", targetIdParam = "identityId")
    public R<Void> unbindMine(@PathVariable("identityId") Long identityId) {
        log.info("自助解绑 IM 账号: identityId={}", identityId);
        bindingService.unbindMine(identityId);
        return R.success();
    }
}
