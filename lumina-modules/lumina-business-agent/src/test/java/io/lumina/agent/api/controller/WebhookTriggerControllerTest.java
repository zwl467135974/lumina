package io.lumina.agent.api.controller;

import io.lumina.agent.config.AgentTriggerProperties;
import io.lumina.agent.service.WebhookTriggerService;
import io.lumina.agent.service.support.WebhookSignatureVerifier;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMethod;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WebhookTriggerController 单元测试
 *
 * <p>固定住两件事：报文按原始字节交给服务层（签名要求逐字节一致）、请求头以小写键传入；拒绝时返回真实 HTTP 状态码
 * 而不是平台统一的 200 + code——调用方是外部系统，按状态码决定是否重试。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class WebhookTriggerControllerTest {

    private static final String TOKEN = "tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";

    private static final String URL = "/api/v1/public/webhooks/triggers/" + TOKEN;

    private static final byte[] BODY = "{\"事件\":\"部署\",\"ok\":true}".getBytes(StandardCharsets.UTF_8);

    @Mock
    private WebhookTriggerService webhookTriggerService;

    private AgentTriggerProperties properties;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        properties = new AgentTriggerProperties();
        mockMvc = MockMvcBuilders.standaloneSetup(new WebhookTriggerController(webhookTriggerService, properties)).build();
    }

    @Test
    void theRawBodyAndTheSignatureHeadersAreHandedToTheService() throws Exception {
        when(webhookTriggerService.accept(eq(TOKEN), eq("1700000000"), eq("nonce-0123456789"), eq("sha256=abc"),
                any(), any(), any())).thenReturn("task-uuid-1");

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(WebhookSignatureVerifier.HEADER_TIMESTAMP, "1700000000")
                        .header(WebhookSignatureVerifier.HEADER_NONCE, "nonce-0123456789")
                        .header(WebhookSignatureVerifier.HEADER_SIGNATURE, "sha256=abc")
                        .header("X-Event", "deploy.finished")
                        .header("X-Forwarded-For", "203.0.113.7, 10.0.0.1")
                        .content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accepted").value(true))
                .andExpect(jsonPath("$.data.taskUuid").value("task-uuid-1"));

        ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<String> clientIp = ArgumentCaptor.forClass(String.class);
        verify(webhookTriggerService).accept(eq(TOKEN), eq("1700000000"), eq("nonce-0123456789"), eq("sha256=abc"),
                body.capture(), headers.capture(), clientIp.capture());
        assertThat(body.getValue()).as("中文报文逐字节透传").containsExactly(BODY);
        assertThat(headers.getValue()).containsEntry("x-event", "deploy.finished")
                .containsEntry("x-lumina-signature", "sha256=abc");
        assertThat(clientIp.getValue()).isEqualTo("203.0.113.7");
    }

    @Test
    void rejectionsCarryTheirRealHttpStatus() throws Exception {
        assertStatus(ErrorCode.AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED, 401, 20083);
        assertStatus(ErrorCode.AGENT_TRIGGER_WEBHOOK_REPLAYED, 409, 20084);
        assertStatus(ErrorCode.AGENT_TRIGGER_WEBHOOK_RATE_LIMITED, 429, 20085);
        assertStatus(ErrorCode.AGENT_TRIGGER_WEBHOOK_DISABLED, 409, 20087);
        assertStatus(ErrorCode.NOT_FOUND, 404, 404);
    }

    @Test
    void everyMethodOtherThanPostIsRejectedWithReal405() throws Exception {
        for (RequestMethod method : List.of(RequestMethod.GET, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE)) {
            mockMvc.perform(request(HttpMethod.valueOf(method.name()), URL))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string("Allow", "POST"))
                    .andExpect(jsonPath("$.code").value(405));
        }
        verify(webhookTriggerService, never()).accept(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void oversizedBodiesAreRefusedWithoutReachingTheService() throws Exception {
        properties.getWebhook().setMaxBodyBytes(16);

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("x".repeat(17).getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errCode").value(20086));

        verify(webhookTriggerService, never()).accept(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aBodyAtTheLimitIsAccepted() throws Exception {
        properties.getWebhook().setMaxBodyBytes(20);
        when(webhookTriggerService.accept(any(), any(), any(), any(), any(), any(), any())).thenReturn("t");
        byte[] body = "{\"event\":\"x\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(body).hasSize(13);

        mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private void assertStatus(ErrorCode code, int httpStatus, int errCode) throws Exception {
        // 上一轮的桩会抛异常，不能用 when(mock.accept(...)) 的方式重新打桩
        doThrow(new BusinessException(code, "rejected"))
                .when(webhookTriggerService).accept(any(), any(), any(), any(), any(), any(), any());

        mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(httpStatus))
                .andExpect(jsonPath("$.errCode").value(errCode))
                .andExpect(jsonPath("$.msg").value("rejected"));
    }
}
