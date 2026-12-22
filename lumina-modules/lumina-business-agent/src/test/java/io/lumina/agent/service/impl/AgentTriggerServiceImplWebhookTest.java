package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.CreateAgentTriggerDTO;
import io.lumina.agent.api.vo.AgentTriggerVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.AgentTriggerDO;
import io.lumina.agent.infrastructure.mapper.AgentTaskMapper;
import io.lumina.agent.infrastructure.mapper.AgentTriggerMapper;
import io.lumina.agent.service.AgentInstanceRegistry;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.support.WebhookPayloadRenderer;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.CryptoUtil;
import io.lumina.notification.event.NotificationEventPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.redisson.api.RedissonClient;

import java.util.List;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentTriggerServiceImpl 的 Webhook 类型用例
 *
 * <p>固定住：创建 Webhook 触发器时生成地址标识与密钥（库里只存密文、明文只回一次）、类型与参数必须匹配、
 * 密钥 / 地址可轮换且旧值立即失效、轮询器只认 CRON、以指定输入触发时异步执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentTriggerServiceImplWebhookTest {

    @Mock
    private AgentTriggerMapper agentTriggerMapper;

    @Mock
    private AgentTaskMapper agentTaskMapper;

    @Mock
    private AgentTaskService agentTaskService;

    @Mock
    private AgentService agentService;

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private NotificationEventPublisher notificationEventPublisher;

    @Mock
    private AgentInstanceRegistry instanceRegistry;

    /** 记录提交过来的任务，不立即执行：入站请求不该等 Agent 跑完 */
    private final List<Runnable> queued = new java.util.ArrayList<>();

    private AgentTriggerServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AgentTriggerServiceImpl(agentTriggerMapper, agentTaskMapper, agentTaskService, agentService,
                redissonClient, notificationEventPublisher, queued::add, instanceRegistry,
                new WebhookPayloadRenderer(new com.fasterxml.jackson.databind.ObjectMapper()));
        lenient().when(agentService.getAgentById(100L)).thenReturn(activeAgent());
        lenient().when(agentTriggerMapper.insert(any(AgentTriggerDO.class))).thenAnswer(inv -> {
            ((AgentTriggerDO) inv.getArgument(0)).setId(11L);
            return 1;
        });
        lenient().when(agentTriggerMapper.selectById(11L)).thenAnswer(inv -> stored);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private AgentTriggerDO stored;

    // ==================== 创建 ====================

    @Test
    void creatingAWebhookTriggerGeneratesTheTokenAndSecretAndStoresOnlyTheEncryptedSecret() {
        BaseContext.setTenantId(3L);
        BaseContext.setUserId(7L);
        stored = null;

        AgentTriggerVO vo = service.createTrigger(webhookRequest(null));

        ArgumentCaptor<AgentTriggerDO> captor = ArgumentCaptor.forClass(AgentTriggerDO.class);
        verify(agentTriggerMapper).insert(captor.capture());
        AgentTriggerDO saved = captor.getValue();
        assertThat(saved.getTriggerType()).isEqualTo(AgentTriggerDO.TYPE_WEBHOOK);
        assertThat(saved.getCronExpr()).isNull();
        assertThat(saved.getNextFireAt()).isNull();
        assertThat(saved.getWebhookToken()).hasSize(43).doesNotContain(".");
        assertThat(saved.getWebhookSecretEnc()).isNotBlank().isNotEqualTo(vo.getWebhookSecret());
        assertThat(CryptoUtil.decrypt(saved.getWebhookSecretEnc())).isEqualTo(vo.getWebhookSecret());
        assertThat(vo.getWebhookSecret()).hasSize(43);
        assertThat(vo.getWebhookPath()).isEqualTo("/api/v1/public/webhooks/triggers/" + saved.getWebhookToken());
        assertThat(vo.getWebhookToken()).isEqualTo(saved.getWebhookToken());
    }

    @Test
    void aCustomSecretIsAcceptedAndEncryptedTheSameWay() {
        stored = null;

        AgentTriggerVO vo = service.createTrigger(webhookRequest("my-custom-secret-0123456789"));

        ArgumentCaptor<AgentTriggerDO> captor = ArgumentCaptor.forClass(AgentTriggerDO.class);
        verify(agentTriggerMapper).insert(captor.capture());
        assertThat(vo.getWebhookSecret()).isEqualTo("my-custom-secret-0123456789");
        assertThat(CryptoUtil.decrypt(captor.getValue().getWebhookSecretEnc())).isEqualTo("my-custom-secret-0123456789");
    }

    @Test
    void typeAndParametersMustMatch() {
        stored = null;

        // WEBHOOK 不能带 cron
        CreateAgentTriggerDTO withCron = webhookRequest(null);
        withCron.setCronExpr("0 0 9 * * *");
        assertRejected(() -> service.createTrigger(withCron), ErrorCode.AGENT_TRIGGER_TYPE_INVALID);

        // CRON 必须带 cron
        CreateAgentTriggerDTO noCron = webhookRequest(null);
        noCron.setTriggerType("CRON");
        assertRejected(() -> service.createTrigger(noCron), ErrorCode.AGENT_TRIGGER_TYPE_INVALID);

        // 未知类型
        CreateAgentTriggerDTO unknown = webhookRequest(null);
        unknown.setTriggerType("SOMEHOW");
        assertRejected(() -> service.createTrigger(unknown), ErrorCode.AGENT_TRIGGER_TYPE_INVALID);

        // 模板里有不认识的占位符
        CreateAgentTriggerDTO badTemplate = webhookRequest(null);
        badTemplate.setPayloadTemplate("{{env.HOME}}");
        assertThatThrownBy(() -> service.createTrigger(badTemplate))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("{{env.HOME}}");

        // 默认类型仍是 CRON：不带 triggerType 的老客户端行为不变
        CreateAgentTriggerDTO legacy = new CreateAgentTriggerDTO();
        legacy.setName("legacy");
        legacy.setAgentId(100L);
        legacy.setCronExpr("0 0 9 * * *");
        legacy.setInputText("跑日报");
        service.createTrigger(legacy);
        ArgumentCaptor<AgentTriggerDO> captor = ArgumentCaptor.forClass(AgentTriggerDO.class);
        verify(agentTriggerMapper).insert(captor.capture());
        assertThat(captor.getValue().getTriggerType()).isEqualTo(AgentTriggerDO.TYPE_CRON);
        assertThat(captor.getValue().getWebhookToken()).isNull();
        verify(agentTriggerMapper, never()).selectDueTriggers();
    }

    // ==================== 轮换 ====================

    @Test
    void rotatingTheSecretInvalidatesTheOldOneAndReturnsTheNewOneOnce() {
        stored = webhookTrigger();
        String oldSecret = CryptoUtil.decrypt(stored.getWebhookSecretEnc());

        AgentTriggerVO rotated = service.rotateWebhookSecret(11L);
        AgentTriggerVO afterwards = service.getTrigger(11L);

        String newSecret = CryptoUtil.decrypt(stored.getWebhookSecretEnc());
        assertThat(newSecret).isNotEqualTo(oldSecret).isEqualTo(rotated.getWebhookSecret());
        assertThat(afterwards.getWebhookSecret()).as("详情接口不返回密钥").isNull();
        assertThat(afterwards.getWebhookPath()).isNotBlank();
    }

    @Test
    void rotatingTheTokenInvalidatesTheOldAddress() {
        stored = webhookTrigger();
        String oldToken = stored.getWebhookToken();

        AgentTriggerVO rotated = service.rotateWebhookToken(11L);

        assertThat(rotated.getWebhookToken()).isNotEqualTo(oldToken).hasSize(43);
        assertThat(stored.getWebhookToken()).isEqualTo(rotated.getWebhookToken());
    }

    @Test
    void tokenRotationGivesUpCleanlyWhenEveryCandidateCollides() {
        stored = webhookTrigger();
        when(agentTriggerMapper.updateById(any(AgentTriggerDO.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_trigger_webhook_token"));

        assertRejected(() -> service.rotateWebhookToken(11L), ErrorCode.INTERNAL_ERROR);
        // 5 次候选全部冲突后放弃，不会把一个没落库的地址回给调用方
        verify(agentTriggerMapper, times(5)).updateById(any(AgentTriggerDO.class));
    }

    @Test
    void webhookOperationsAreRefusedForCronTriggers() {
        stored = cronTrigger();

        assertRejected(() -> service.rotateWebhookSecret(11L), ErrorCode.AGENT_TRIGGER_TYPE_INVALID);
        assertRejected(() -> service.rotateWebhookToken(11L), ErrorCode.AGENT_TRIGGER_TYPE_INVALID);
        verify(agentTriggerMapper, never()).updateById(any(AgentTriggerDO.class));
    }

    // ==================== 触发 ====================

    @Test
    void fireWithInputRecordsTheTaskAndRunsItOffTheRequestThread() {
        stored = webhookTrigger();
        stored.setTenantId(3L);

        String taskUuid = service.fireWithInput(stored, "处理部署事件\n\n----- WEBHOOK PAYLOAD -----");

        ArgumentCaptor<io.lumina.agent.infrastructure.entity.AgentTaskDO> task =
                ArgumentCaptor.forClass(io.lumina.agent.infrastructure.entity.AgentTaskDO.class);
        verify(agentTaskMapper).insert(task.capture());
        assertThat(task.getValue().getTaskUuid()).isEqualTo(taskUuid);
        assertThat(task.getValue().getInputText()).startsWith("处理部署事件");
        assertThat(task.getValue().getTriggerId()).isEqualTo(11L);
        assertThat(task.getValue().getTenantId()).isEqualTo(3L);
        assertThat(queued).hasSize(1);
        verify(agentTaskService, never()).executeTask(anyString(), any());
        assertThat(BaseContext.getUserId()).as("入站线程的上下文已清理").isNull();

        queued.get(0).run();
        ArgumentCaptor<io.lumina.common.core.LoginContext> context =
                ArgumentCaptor.forClass(io.lumina.common.core.LoginContext.class);
        verify(agentTaskService).executeTask(eq(taskUuid), context.capture());
        // 以触发器归属租户的 system 身份执行，不是入站请求的匿名身份
        assertThat(context.getValue().tenantId()).isEqualTo(3L);
        verify(agentTriggerMapper).updateFired(11L, "SUCCESS", null);
        assertThat(BaseContext.getTenantId()).isNull();
    }

    @Test
    void resumingAWebhookTriggerDoesNotParseACron() {
        stored = webhookTrigger();
        stored.setEnabled(0);

        service.resume(11L);

        assertThat(stored.getEnabled()).isEqualTo(1);
        assertThat(stored.getNextFireAt()).isNull();
    }

    // ==================== 辅助 ====================

    private static CreateAgentTriggerDTO webhookRequest(String secret) {
        CreateAgentTriggerDTO dto = new CreateAgentTriggerDTO();
        dto.setTriggerType("WEBHOOK");
        dto.setName("deploy-hook");
        dto.setAgentId(100L);
        dto.setInputText("处理这次部署事件");
        dto.setPayloadTemplate("事件 {{payload.event}}");
        dto.setWebhookSecret(secret);
        return dto;
    }

    private static AgentTriggerDO webhookTrigger() {
        AgentTriggerDO trigger = new AgentTriggerDO();
        trigger.setId(11L);
        trigger.setAgentId(100L);
        trigger.setTenantId(3L);
        trigger.setTriggerType(AgentTriggerDO.TYPE_WEBHOOK);
        trigger.setWebhookToken("tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG");
        trigger.setWebhookSecretEnc(CryptoUtil.encrypt("s3cr3t-0123456789-abcdefghijklmnopqrs"));
        trigger.setInputText("处理这次部署事件");
        trigger.setEnabled(1);
        trigger.setIsDeleted(0);
        return trigger;
    }

    private static AgentTriggerDO cronTrigger() {
        AgentTriggerDO trigger = webhookTrigger();
        trigger.setTriggerType(AgentTriggerDO.TYPE_CRON);
        trigger.setCronExpr("0 0 9 * * *");
        return trigger;
    }

    private static Agent activeAgent() {
        Agent agent = new Agent();
        agent.setStatus(1);
        return agent;
    }

    private static void assertRejected(Runnable call, ErrorCode expected) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }
}
