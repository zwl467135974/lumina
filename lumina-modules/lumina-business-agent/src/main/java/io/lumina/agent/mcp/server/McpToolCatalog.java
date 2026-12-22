package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.event.AuditEvent;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 把 {@link LuminaMcpTool} 装配成 MCP 的工具规格，并统一处理鉴权、上下文、参数校验、结果序列化与审计
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class McpToolCatalog {

    /** 调用方主体在 McpTransportContext 里的键 */
    public static final String CALLER_KEY = "lumina.caller";

    private final List<LuminaMcpTool> tools;

    /** 每个工具的入参结构（工具名 → 已声明的参数名与必填项），装配时解析一次 */
    private final Map<String, ArgumentSchema> schemas = new TreeMap<>();

    private final ObjectMapper objectMapper;

    private final ApplicationEventPublisher eventPublisher;

    public McpToolCatalog(List<LuminaMcpTool> tools, ObjectMapper objectMapper,
                          ApplicationEventPublisher eventPublisher) {
        this.tools = new ArrayList<>(tools);
        this.tools.sort(Comparator.comparing(LuminaMcpTool::name));
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        for (LuminaMcpTool tool : this.tools) {
            // 装配期就解析：Schema 写坏了应用直接起不来，不会带着坏 Schema 上线
            this.schemas.put(tool.name(), parse(tool));
        }
    }

    public List<LuminaMcpTool> tools() {
        return List.copyOf(tools);
    }

    /**
     * 工具规格列表（供 McpServer 注册）
     */
    public List<McpStatelessServerFeatures.SyncToolSpecification> specifications() {
        List<McpStatelessServerFeatures.SyncToolSpecification> specs = new ArrayList<>(tools.size());
        for (LuminaMcpTool tool : tools) {
            specs.add(McpStatelessServerFeatures.SyncToolSpecification.builder()
                    .tool(toMcpTool(tool))
                    .callHandler((context, request) -> invoke(tool, context, request.arguments()))
                    .build());
        }
        return specs;
    }

    McpSchema.Tool toMcpTool(LuminaMcpTool tool) {
        return McpSchema.Tool.builder()
                .name(tool.name())
                .title(tool.title())
                .description(tool.description())
                .inputSchema(schemas.get(tool.name()).jsonSchema())
                // 与 ReadOnlyToolClassifier 的语义一致：只有可证明无副作用的工具才标 readOnlyHint
                .annotations(new McpSchema.ToolAnnotations(tool.title(), tool.readOnly(), tool.destructive(),
                        tool.idempotent(), tool.openWorld(), null))
                .build();
    }

    /**
     * 工具声明的 JSON Schema 字符串 → SDK 的 {@link McpSchema.JsonSchema}
     *
     * <p>工具侧用字符串声明（便于阅读与校验），这里统一解析并保留参数名，供调用时做结构校验。
     */
    private ArgumentSchema parse(LuminaMcpTool tool) {
        JsonNode schema;
        try {
            schema = objectMapper.readTree(tool.inputSchema());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("MCP 工具 " + tool.name() + " 的 inputSchema 不是合法 JSON", e);
        }
        if (!"object".equals(schema.path("type").asText()) || !schema.path("properties").isObject()) {
            throw new IllegalStateException("MCP 工具 " + tool.name() + " 的 inputSchema 必须是带 properties 的 object");
        }
        List<String> required = objectMapper.convertValue(schema.path("required"),
                new TypeReference<List<String>>() { });
        Set<String> propertyNames = new LinkedHashSet<>();
        schema.path("properties").fieldNames().forEachRemaining(propertyNames::add);
        if (required != null && !propertyNames.containsAll(required)) {
            throw new IllegalStateException("MCP 工具 " + tool.name() + " 的 required 引用了未声明的参数");
        }
        return new ArgumentSchema(
                new McpSchema.JsonSchema(
                        "object",
                        objectMapper.convertValue(schema.path("properties"), new TypeReference<Map<String, Object>>() { }),
                        required == null ? List.of() : required,
                        schema.path("additionalProperties").isBoolean()
                                ? schema.path("additionalProperties").asBoolean() : null,
                        null,
                        null),
                propertyNames,
                required == null ? Set.of() : new LinkedHashSet<>(required));
    }

    /**
     * 调用工具：恢复调用方上下文 → 校验权限 → 校验参数结构 → 执行 → JSON 结果；错误以 isError 返回，不中断协议
     *
     * <p>审计口径与 Controller 一致：会改变状态的工具（{@link LuminaMcpTool#audited()}）无论成败都留痕；
     * 参数校验失败（{@link McpToolException}）不写——对应 Controller 上 {@code @Valid} 拦下的 400。
     */
    McpSchema.CallToolResult invoke(LuminaMcpTool tool, McpTransportContext context, Map<String, Object> args) {
        long start = System.currentTimeMillis();
        McpCaller caller = context != null && context.get(CALLER_KEY) instanceof McpCaller value ? value : null;
        try {
            if (caller == null) {
                return error("Unauthenticated: the MCP endpoint requires a Bearer token.");
            }
            caller.apply();
            String[] required = tool.requiredPermissions();
            if (required.length > 0 && Arrays.stream(required).noneMatch(BaseContext::hasPermission)) {
                audit(tool, caller, false, "permission denied: " + String.join("|", required), 0);
                return error("Permission denied: tool " + tool.name() + " requires one of "
                        + String.join(", ", required) + ".");
            }
            validateArguments(tool, args);
            Object result = tool.call(args);
            audit(tool, caller, true, null, System.currentTimeMillis() - start);
            return new McpSchema.CallToolResult(List.of(new McpSchema.TextContent(
                    objectMapper.writeValueAsString(result != null ? result : Map.of()))), false);
        } catch (McpToolException e) {
            return error(e.getMessage());
        } catch (BusinessException e) {
            log.info("MCP 工具被拒绝: tool={}, message={}", tool.name(), e.getMessage());
            audit(tool, caller, false, e.getMessage(), System.currentTimeMillis() - start);
            return error(e.getMessage());
        } catch (Exception e) {
            // 未预期异常的 message 可能带着连接串、SQL 片段等内部信息：只进日志与审计，不下发给客户端
            String reference = UUID.randomUUID().toString().substring(0, 8);
            log.error("MCP 工具执行失败: tool={}, reference={}", tool.name(), reference, e);
            audit(tool, caller, false, "unexpected error, reference=" + reference + ": " + e.getMessage(),
                    System.currentTimeMillis() - start);
            return error("Tool execution failed (reference " + reference + "). See the Lumina server logs.");
        } finally {
            BaseContext.clear();
        }
    }

    /**
     * 按工具声明的 Schema 校验参数结构：未声明的参数与缺失的必填参数都在进工具之前拦下
     *
     * <p>SDK 不在服务端按 inputSchema 校验实参；工具 Schema 里声明了 {@code additionalProperties:false}，
     * 服务端就得自己兑现——否则客户端模型传错的参数名会被静默忽略，工具拿着半截参数往下跑。
     */
    private void validateArguments(LuminaMcpTool tool, Map<String, Object> args) {
        ArgumentSchema schema = schemas.get(tool.name());
        Set<String> present = args == null ? Set.of() : args.keySet();
        Set<String> unknown = new LinkedHashSet<>(present);
        unknown.removeAll(schema.propertyNames());
        if (!unknown.isEmpty()) {
            throw new McpToolException("Unknown argument(s) for " + tool.name() + ": " + String.join(", ", unknown)
                    + "; accepted: " + String.join(", ", schema.propertyNames()));
        }
        Set<String> missing = new LinkedHashSet<>(schema.required());
        missing.removeAll(present);
        if (!missing.isEmpty()) {
            throw new McpToolException("Missing required argument(s): " + String.join(", ", missing));
        }
    }

    private McpSchema.CallToolResult error(String message) {
        return new McpSchema.CallToolResult(List.of(new McpSchema.TextContent(
                message != null ? message : "Tool execution failed")), true);
    }

    /**
     * 只有会改变状态的工具写审计（与 Controller 的写操作审计一致），只读查询不写
     */
    private void audit(LuminaMcpTool tool, McpCaller caller, boolean success, String errorMsg, long durationMs) {
        if (!tool.audited()) {
            return;
        }
        try {
            eventPublisher.publishEvent(AuditEvent.builder()
                    .module("mcp_server")
                    .action("EXECUTE")
                    .description("MCP 调用工具 " + tool.name())
                    .targetType("McpTool")
                    .targetId(tool.name())
                    .success(success)
                    .errorMsg(errorMsg)
                    .durationMs(durationMs)
                    .tenantId(caller != null ? caller.tenantId() : null)
                    .userId(caller != null ? caller.userId() : null)
                    .username(caller != null ? caller.username() : null)
                    .agentId(caller != null ? caller.agentId() : null)
                    .requestMethod("MCP")
                    .build());
        } catch (Exception e) {
            log.warn("MCP 工具审计事件发布失败: {}", e.getMessage());
        }
    }

    /**
     * 工具的入参结构
     *
     * @param jsonSchema  下发给客户端的 Schema
     * @param propertyNames 已声明的参数名
     * @param required    必填参数名
     */
    private record ArgumentSchema(McpSchema.JsonSchema jsonSchema, Set<String> propertyNames, Set<String> required) {
    }
}
