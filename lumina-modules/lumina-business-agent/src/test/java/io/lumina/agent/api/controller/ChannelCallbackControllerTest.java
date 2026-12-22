package io.lumina.agent.api.controller;

import io.lumina.agent.channel.ChannelCallback;
import io.lumina.agent.channel.ChannelResponse;
import io.lumina.agent.config.InboundChannelProperties;
import io.lumina.agent.service.ChannelCallbackService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ChannelCallbackController 单元测试
 *
 * <p>固定住三件事：平台应答内容原样写出（企微纯文本 success / 飞书 JSON）、报文按原始字节与查询串 / 请求头
 * 交给服务层、拒绝时返回真实 HTTP 状态码而不是平台统一的 200 + code。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ChannelCallbackControllerTest {

    private static final String TOKEN = "tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";

    private static final String URL = "/api/v1/public/channels/WECOM/" + TOKEN;

    private static final byte[] BODY = "<xml><Encrypt><![CDATA[abc]]></Encrypt></xml>".getBytes(StandardCharsets.UTF_8);

    @Mock
    private ChannelCallbackService callbackService;

    private InboundChannelProperties properties;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        properties = new InboundChannelProperties();
        mockMvc = MockMvcBuilders.standaloneSetup(new ChannelCallbackController(callbackService, properties)).build();
    }

    @Test
    void wecomUrlVerificationEchoesTheChallengeAsPlainText() throws Exception {
        when(callbackService.handle(eq("WECOM"), eq(TOKEN), any()))
                .thenReturn(ChannelResponse.text("1616140317555161061"));

        mockMvc.perform(get(URL)
                        .param("msg_signature", "477715d11cdb4164915debcba66cb864d751f3e6")
                        .param("timestamp", "1409659813")
                        .param("nonce", "1372623149")
                        .param("echostr", "RypEvHKD8"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/plain;charset=UTF-8"))
                .andExpect(content().string("1616140317555161061"));

        ArgumentCaptor<ChannelCallback> callback = ArgumentCaptor.forClass(ChannelCallback.class);
        verify(callbackService).handle(eq("WECOM"), eq(TOKEN), callback.capture());
        assertThat(callback.getValue().method()).isEqualTo("GET");
        assertThat(callback.getValue().query()).containsEntry("msg_signature", "477715d11cdb4164915debcba66cb864d751f3e6")
                .containsEntry("echostr", "RypEvHKD8");
        assertThat(callback.getValue().body()).isEmpty();
    }

    @Test
    void theRawBodyQueryAndLowercaseHeadersAreHandedToTheService() throws Exception {
        when(callbackService.handle(eq("WECOM"), eq(TOKEN), any())).thenReturn(ChannelResponse.text("success"));

        mockMvc.perform(post(URL + "?msg_signature=s&timestamp=1&nonce=2")
                        .header("Content-Type", "text/xml")
                        .header("X-Lark-Request-Timestamp", "1700000000")
                        .content(BODY))
                .andExpect(status().isOk())
                .andExpect(content().string("success"));

        ArgumentCaptor<ChannelCallback> callback = ArgumentCaptor.forClass(ChannelCallback.class);
        verify(callbackService).handle(eq("WECOM"), eq(TOKEN), callback.capture());
        assertThat(callback.getValue().method()).isEqualTo("POST");
        assertThat(callback.getValue().query()).containsEntry("msg_signature", "s").containsEntry("nonce", "2");
        assertThat(callback.getValue().headers()).containsEntry("x-lark-request-timestamp", "1700000000");
        assertThat(callback.getValue().bodyText()).isEqualTo(new String(BODY, StandardCharsets.UTF_8));
    }

    @Test
    void jsonAcksKeepTheirOwnContentTypeAndEmptyAcksStayEmpty() throws Exception {
        when(callbackService.handle(eq("WECOM"), eq(TOKEN), any()))
                .thenReturn(ChannelResponse.json("{\"code\":0,\"msg\":\"success\"}"))
                .thenReturn(ChannelResponse.ok());

        mockMvc.perform(post(URL).content(BODY))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/json;charset=UTF-8"))
                .andExpect(content().string("{\"code\":0,\"msg\":\"success\"}"));

        mockMvc.perform(post(URL).content(BODY))
                .andExpect(status().isOk())
                .andExpect(content().string(""));
    }

    @Test
    void rejectionsUseRealHttpStatusCodes() throws Exception {
        when(callbackService.handle(eq("WECOM"), eq(TOKEN), any()))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_NOT_FOUND, "通道不存在或回调地址已失效"))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_CALLBACK_REJECTED))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_DISABLED));

        mockMvc.perform(post(URL).content(BODY))
                .andExpect(status().isNotFound())
                .andExpect(content().string("通道不存在或回调地址已失效"));
        mockMvc.perform(post(URL).content(BODY))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(URL).content(BODY))
                .andExpect(status().isConflict());
    }

    @Test
    void oversizedBodiesAreRejectedWithoutReachingTheService() throws Exception {
        properties.setMaxBodyBytes(16);

        mockMvc.perform(post(URL).content(new byte[64]))
                .andExpect(status().isBadRequest());

        verify(callbackService, never()).handle(any(), any(), any());
    }

    @Test
    void otherMethodsAreRejectedWithAllow() throws Exception {
        for (HttpMethod method : new HttpMethod[]{HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.HEAD}) {
            mockMvc.perform(request(method, URL))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string("Allow", "GET,POST"));
        }
    }
}
