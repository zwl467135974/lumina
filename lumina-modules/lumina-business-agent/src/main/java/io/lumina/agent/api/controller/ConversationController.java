package io.lumina.agent.api.controller;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.agent.api.dto.SteeringMessageDTO;
import io.lumina.agent.api.vo.ConversationVO;
import io.lumina.agent.api.vo.MessageVO;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.infrastructure.entity.MessageDO;
import io.lumina.agent.service.ConversationService;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.web.bind.annotation.*;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import java.util.stream.Collectors;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;

/**
 * 会话 Controller
 *
 * <p>提供会话生命周期管理与历史消息查询接口。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@Slf4j
@Tag(name = "会话管理", description = "会话生命周期管理与历史消息查询")
@RestController
// 会话随对话产生：agent:execute（API Token 的默认 scope）或 agent:list 任一即可
@RequirePermission({"agent:list", "agent:execute"})
@RequestMapping("/api/v1/conversations")
@Validated
@RequiredArgsConstructor
public class ConversationController {

    private final ConversationService conversationService;

    private final io.lumina.agent.steering.SteeringMessageStore steeringMessageStore;

    private final io.lumina.agent.config.LuminaAgentProperties agentProperties;

    /**
     * 创建会话
     *
     * @param agentId 关联 Agent ID
     * @param title   会话标题（可选）
     */
    @Audit(module = "conversation", action = "CREATE", description = "创建会话")
    @Operation(summary = "创建会话")
    @PostMapping
    public R<ConversationVO> create(
            @RequestParam Long agentId,
            @RequestParam(required = false) String title) {
        log.info("创建会话: agentId={}, title={}", agentId, title);
        ConversationDO conv = conversationService.createConversation(agentId, title);
        return R.success(toVO(conv));
    }

    /**
     * 投递运行中转向消息（steering，v3.14 批次 3.2）
     *
     * <p>向执行中的会话注入调整指令：工具轮间经工具结果搭车转达（即时生效），
     * 段边界经 USER 消息正规注入。消息一次性消费。
     *
     * <p>访问控制：经 {@link ConversationService#getByUuid} 完成租户与属主校验，
     * 仅会话属主或租户管理员可投递；会话不存在或无权访问时请求失败，消息不入队。
     *
     * @param conversationId 目标会话 ID
     * @param dto            转向消息
     */
    @Audit(module = "conversation", action = "CREATE", description = "投递运行中转向消息")
    @Operation(summary = "投递运行中转向消息（steering）")
    @PostMapping("/{conversationId}/steering")
    public R<Void> steer(@PathVariable String conversationId,
                         @jakarta.validation.Valid @RequestBody SteeringMessageDTO dto) {
        if (!agentProperties.getSteering().isEnabled()) {
            return R.fail("运行中转向功能未启用（lumina.agent.steering.enabled）");
        }
        conversationService.getByUuid(conversationId);
        log.info("投递运行中转向消息: conversationId={}, 长度={}", conversationId, dto.getMessage().length());
        steeringMessageStore.offer(conversationId, dto.getMessage());
        return R.success();
    }

    /**
     * 分页查询会话列表
     */
    @Operation(summary = "分页查询会话列表")
    @GetMapping
    public R<PageResult<ConversationVO>> list(
            @RequestParam(required = false) Long agentId,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "20") @Min(1) Integer pageSize) {
        PageResult<ConversationDO> result = conversationService.listConversations(agentId, pageNum, pageSize);

        PageResult<ConversationVO> voResult = new PageResult<>();
        voResult.setPageNum(result.getPageNum());
        voResult.setPageSize(result.getPageSize());
        voResult.setTotal(result.getTotal());
        voResult.setPages(result.getPages());
        voResult.setList(result.getList().stream().map(this::toVO).collect(Collectors.toList()));

        return R.success(voResult);
    }

    /**
     * 获取会话详情
     */
    @Operation(summary = "获取会话详情")
    @GetMapping("/{uuid}")
    public R<ConversationVO> get(@PathVariable("uuid") String uuid) {
        ConversationDO conv = conversationService.getByUuid(uuid);
        return R.success(toVO(conv));
    }

    /**
     * 删除会话（逻辑删除 + 清空记忆）
     */
    @Audit(module = "conversation", action = "DELETE", description = "删除会话")
    @Operation(summary = "删除会话（逻辑删除+清空记忆）")
    @DeleteMapping("/{uuid}")
    public R<Void> delete(@PathVariable("uuid") String uuid) {
        log.info("删除会话: uuid={}", uuid);
        conversationService.deleteByUuid(uuid);
        return R.success();
    }

    /**
     * 分页查询会话历史消息
     */
    @Operation(summary = "分页查询会话历史消息")
    @GetMapping("/{uuid}/messages")
    public R<PageResult<MessageVO>> messages(
            @PathVariable("uuid") String uuid,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "50") @Min(1) Integer pageSize) {
        PageResult<MessageDO> result = conversationService.listMessages(uuid, pageNum, pageSize);

        PageResult<MessageVO> voResult = new PageResult<>();
        voResult.setPageNum(result.getPageNum());
        voResult.setPageSize(result.getPageSize());
        voResult.setTotal(result.getTotal());
        voResult.setPages(result.getPages());
        voResult.setList(result.getList().stream().map(m -> {
            MessageVO vo = new MessageVO();
            BeanUtils.copyProperties(m, vo);
            return vo;
        }).collect(Collectors.toList()));

        return R.success(voResult);
    }

    private ConversationVO toVO(ConversationDO conv) {
        ConversationVO vo = new ConversationVO();
        BeanUtils.copyProperties(conv, vo);
        return vo;
    }
}
