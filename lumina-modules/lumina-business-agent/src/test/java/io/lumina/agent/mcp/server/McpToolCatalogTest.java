package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.mcp.server.tool.ListAgentsTool;
import io.lumina.agent.mcp.server.tool.ListWorkflowsTool;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.event.AuditEvent;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * McpToolCatalog 单元测试
 *
 * <p>固定住 MCP 调用链上的三件事：权限按主体校验（OR 语义）、错误以 isError 返回而不中断协议、
 * 会改变状态的工具无论成败都留审计。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class McpToolCatalogTest {

    @Mock
    private ApplicationEventPublisher publisher;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== 装配 ====================

    @Test
    void specificationsAreSortedByNameAndCarryTheToolAnnotations() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("zeta", new String[]{"a:list"}, true, args -> "z"),
                        tool("alpha", new String[]{"a:execute"}, false, args -> "a")),
                objectMapper, publisher);

        List<McpStatelessServerFeatures.SyncToolSpecification> specs = catalog.specifications();

        assertThat(specs).extracting(spec -> spec.tool().name()).containsExactly("alpha", "zeta");
        assertThat(specs.get(0).tool().annotations().readOnlyHint()).isFalse();
        assertThat(specs.get(0).tool().annotations().destructiveHint()).isTrue();
        assertThat(specs.get(0).tool().annotations().openWorldHint()).isTrue();
        assertThat(specs.get(1).tool().annotations().openWorldHint()).isFalse();
        assertThat(specs.get(1).tool().annotations().destructiveHint()).isFalse();
        assertThat(specs.get(1).tool().annotations().readOnlyHint()).isTrue();
        assertThat(specs.get(1).tool().annotations().idempotentHint()).isTrue();
        // SDK 把 inputSchema 字符串解析成 JsonSchema 记录；关闭额外属性必须保留下来，客户端模型才不会塞未声明参数
        assertThat(specs.get(1).tool().inputSchema().type()).isEqualTo("object");
        assertThat(specs.get(0).tool().inputSchema().additionalProperties()).isFalse();
    }

    // ==================== 认证与权限 ====================

    @Test
    void callWithoutACallerIsRejected() {
        McpToolCatalog catalog = new McpToolCatalog(List.of(tool("t", new String[]{"a:list"}, true, args -> "x")),
                objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0), contextOf(null), Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Unauthenticated");
    }

    @Test
    void anyOfTheDeclaredPermissionsIsEnough() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:list", "a:execute"}, true, args -> "ok")),
                objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0),
                contextOf(caller(7L, "a:execute")), Map.of());

        assertThat(result.isError()).isFalse();
        assertThat(text(result)).isEqualTo("\"ok\"");
    }

    @Test
    void callerWithoutAnyDeclaredPermissionIsDeniedAndAudited() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:list", "a:execute"}, false, args -> "never")),
                objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0),
                contextOf(caller(7L, "b:list")), Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Permission denied").contains("a:list, a:execute");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        AuditEvent audit = (AuditEvent) event.getValue();
        assertThat(audit.isSuccess()).isFalse();
        assertThat(audit.getErrorMsg()).isEqualTo("permission denied: a:list|a:execute");
        assertThat(audit.getUserId()).isEqualTo(7L);
        assertThat(audit.getTenantId()).isEqualTo(3L);
    }

    @Test
    void superAdminHoldsEveryPermission() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:list"}, true, args -> "ok")), objectMapper, publisher);
        McpCaller admin = new McpCaller(3L, 1L, null, null, "admin", new String[]{"SUPER_ADMIN"}, null);

        assertThat(catalog.invoke(catalog.tools().get(0), contextOf(admin), Map.of()).isError()).isFalse();
    }

    @Test
    void agentCredentialsOnlyGetWhatTheirScopeGrants() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"workflow:execute"}, false, args -> "never")),
                objectMapper, publisher);
        McpCaller agent = new McpCaller(3L, null, 42L, 42L, "bot", new String[]{"AGENT_CLIENT"},
                new String[]{"agent:execute"});

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0), contextOf(agent), Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Permission denied");
    }

    // ==================== 执行、错误与审计 ====================

    @Test
    void mutatingToolWritesASuccessAuditCarryingTheCallerIdentity() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:execute"}, false, args -> Map.of("answer", 42))),
                objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0),
                contextOf(caller(7L, "a:execute")), Map.of());

        assertThat(result.isError()).isFalse();
        assertThat(text(result)).isEqualTo("{\"answer\":42}");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        AuditEvent audit = (AuditEvent) event.getValue();
        assertThat(audit.getModule()).isEqualTo("mcp_server");
        assertThat(audit.getAction()).isEqualTo("EXECUTE");
        assertThat(audit.getTargetType()).isEqualTo("McpTool");
        assertThat(audit.getTargetId()).isEqualTo("t");
        assertThat(audit.getRequestMethod()).isEqualTo("MCP");
        assertThat(audit.isSuccess()).isTrue();
        assertThat(audit.getUserId()).isEqualTo(7L);
    }

    @Test
    void readOnlyToolDoesNotWriteAudit() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:list"}, true, args -> "ok")), objectMapper, publisher);

        catalog.invoke(catalog.tools().get(0), contextOf(caller(7L, "a:list")), Map.of());

        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void agentIdentityIsAttributedInAudit() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"agent:execute"}, false, args -> "ok")), objectMapper, publisher);
        McpCaller agent = new McpCaller(3L, null, 42L, 42L, "bot", new String[]{"AGENT_CLIENT"},
                new String[]{"agent:execute"});

        catalog.invoke(catalog.tools().get(0), contextOf(agent), Map.of());

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        AuditEvent audit = (AuditEvent) event.getValue();
        assertThat(audit.getAgentId()).isEqualTo(42L);
        assertThat(audit.getUserId()).isNull();
        assertThat(audit.getUsername()).isEqualTo("bot");
    }

    @Test
    void businessExceptionBecomesAnIsErrorResultAndAFailureAudit() {
        McpToolCatalog catalog = new McpToolCatalog(List.of(tool("t", new String[]{"a:execute"}, false, args -> {
            throw new BusinessException(ErrorCode.FORBIDDEN, "workflow not published");
        })), objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0),
                contextOf(caller(7L, "a:execute")), Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("workflow not published");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(((AuditEvent) event.getValue()).isSuccess()).isFalse();
    }

    @Test
    void argumentErrorsAreReturnedWithoutAuditLikeControllerValidation() {
        McpToolCatalog catalog = new McpToolCatalog(List.of(tool("t", new String[]{"a:execute"}, false, args -> {
            throw new McpToolException("Missing required argument: task");
        })), objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0),
                contextOf(caller(7L, "a:execute")), Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Missing required argument: task");
        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void unexpectedFailureDoesNotLeakInternalDetailsAndIsAudited() {
        McpToolCatalog catalog = new McpToolCatalog(List.of(tool("t", new String[]{"a:execute"}, false, args -> {
            throw new IllegalStateException("jdbc:mysql://root:secret@db/lumina");
        })), objectMapper, publisher);

        McpSchema.CallToolResult result = catalog.invoke(catalog.tools().get(0),
                contextOf(caller(7L, "a:execute")), Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result))
                .as("未预期异常的 message 可能带着连接串、SQL 片段，不能下发给 MCP 客户端")
                .startsWith("Tool execution failed (reference ")
                .doesNotContain("secret");
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(((AuditEvent) event.getValue()).isSuccess()).isFalse();
    }

    @Test
    void nullResultIsSerializedAsAnEmptyObject() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:list"}, true, args -> null)), objectMapper, publisher);

        assertThat(text(catalog.invoke(catalog.tools().get(0), contextOf(caller(7L, "a:list")), Map.of())))
                .isEqualTo("{}");
    }

    @Test
    void contextIsClearedAfterTheCall() {
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:list"}, true, args -> "ok")), objectMapper, publisher);

        catalog.invoke(catalog.tools().get(0), contextOf(caller(7L, "a:list")), Map.of());

        assertThat(BaseContext.getUserId()).isNull();
        assertThat(BaseContext.getTenantId()).isNull();
    }

    @Test
    void theToolSeesTheCallersTenantAndPermissions() {
        Map<String, Object> seen = new HashMap<>();
        McpToolCatalog catalog = new McpToolCatalog(List.of(tool("t", new String[]{"a:list"}, true, args -> {
            seen.put("userId", BaseContext.getUserId());
            seen.put("tenantId", BaseContext.getTenantId());
            seen.put("canExecute", BaseContext.hasPermission("a:execute"));
            return "ok";
        })), objectMapper, publisher);

        catalog.invoke(catalog.tools().get(0), contextOf(caller(7L, "a:list")), Map.of());

        assertThat(seen).containsEntry("userId", 7L).containsEntry("tenantId", 3L).containsEntry("canExecute", false);
    }

    @Test
    void auditPublishingFailureNeverBreaksTheProtocol() {
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down")).when(publisher).publishEvent(any());
        McpToolCatalog catalog = new McpToolCatalog(
                List.of(tool("t", new String[]{"a:execute"}, false, args -> "ok")), objectMapper, publisher);

        assertThat(catalog.invoke(catalog.tools().get(0), contextOf(caller(7L, "a:execute")), Map.of()).isError())
                .isFalse();
    }

    @Test
    void discoveryToolsAcceptTheirExecutePermission() {
        assertThat(new ListAgentsTool(null).requiredPermissions()).containsExactly("agent:list", "agent:execute");
        assertThat(new ListWorkflowsTool(null).requiredPermissions())
                .containsExactly("workflow:list", "workflow:execute");
    }

    // ==================== 辅助 ====================

    private static LuminaMcpTool tool(String name, String[] permissions, boolean readOnly,
                                      Function<Map<String, Object>, Object> body) {
        return new LuminaMcpTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String title() {
                return name;
            }

            @Override
            public String description() {
                return name;
            }

            @Override
            public String inputSchema() {
                return "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";
            }

            @Override
            public String[] requiredPermissions() {
                return permissions;
            }

            @Override
            public boolean readOnly() {
                return readOnly;
            }

            @Override
            public boolean destructive() {
                return !readOnly;
            }

            @Override
            public boolean idempotent() {
                return readOnly;
            }

            @Override
            public boolean openWorld() {
                return !readOnly;
            }

            @Override
            public Object call(Map<String, Object> args) {
                return body.apply(args);
            }
        };
    }

    private static McpCaller caller(long userId, String... permissions) {
        return new McpCaller(3L, userId, null, null, "user-" + userId, new String[]{"API_CLIENT"}, permissions);
    }

    /** 与 McpServerConfig 的 contextExtractor 等价：把守卫固化的主体放进传输上下文 */
    private static McpTransportContext contextOf(McpCaller caller) {
        return caller == null ? McpTransportContext.EMPTY
                : McpTransportContext.create(Map.of(McpToolCatalog.CALLER_KEY, caller));
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }
}
