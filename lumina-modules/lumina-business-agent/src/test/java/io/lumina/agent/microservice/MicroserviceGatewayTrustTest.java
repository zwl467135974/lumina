package io.lumina.agent.microservice;

import io.lumina.common.constant.Constants;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 微服务模式下 Agent 服务的信任边界
 *
 * <p>身份头可以伪造，能直连服务端口的人可以自称任何用户、任何角色。配置了内部令牌之后，
 * 只有经网关转发的请求（带正确的 X-Lumina-Gateway-Token）才会被处理。
 * 这里在 Agent 服务自己的上下文（无 base）里开启令牌，验证它与身份链是串联生效的。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootTest(classes = AgentServiceOnlyApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "lumina.security.gateway.token=microservice-trust-token-0123456789abcdef0123456789abcdef")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MicroserviceGatewayTrustTest {

    private static final String TOKEN = "microservice-trust-token-0123456789abcdef0123456789abcdef";

    @Autowired
    private MockMvc mockMvc;

    private static MockHttpServletRequestBuilder forgedAdmin() {
        return get("/api/v1/agents").header("X-User-Id", "1").header("X-Tenant-Id", "0").header("X-Roles", "SUPER_ADMIN");
    }

    @Test
    void withoutTheGatewayTokenEvenForgedSuperAdminIsRejected() throws Exception {
        mockMvc.perform(forgedAdmin())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.msg").value("请求未经网关转发"));
    }

    @Test
    void wrongGatewayTokenIsRejected() throws Exception {
        mockMvc.perform(forgedAdmin().header(Constants.GATEWAY_TOKEN_HEADER, "not-the-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void withTheGatewayTokenTheIdentityChainStillApplies() throws Exception {
        // 过了信任校验之后，该有的权限校验一样不少：带令牌的超级管理员放行，只有查看权限的用户不能创建
        mockMvc.perform(forgedAdmin().header(Constants.GATEWAY_TOKEN_HEADER, TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/api/v1/agents").header(Constants.GATEWAY_TOKEN_HEADER, TOKEN)
                        .header("X-User-Id", "94301").header("X-Tenant-Id", "9431").header("X-Permissions", "agent:list"))
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(post("/api/v1/agents").header(Constants.GATEWAY_TOKEN_HEADER, TOKEN)
                        .header("X-User-Id", "94301").header("X-Tenant-Id", "9431").header("X-Permissions", "agent:list")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"agentName\":\"x\"}"))
                .andExpect(jsonPath("$.code").value(403));
    }
}
