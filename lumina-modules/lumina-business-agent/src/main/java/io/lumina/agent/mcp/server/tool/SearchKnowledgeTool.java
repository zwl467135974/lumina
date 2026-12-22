package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolException;
import io.lumina.agent.mcp.server.McpToolSupport;
import io.lumina.agent.service.KnowledgeService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具：知识库混合检索（向量 + 关键词）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class SearchKnowledgeTool implements LuminaMcpTool {

    static final int DEFAULT_LIMIT = 5;

    static final int MAX_LIMIT = 20;

    static final int MAX_QUERY_LENGTH = 500;

    /** 单条命中文本最大保留长度（避免把整篇文档塞进客户端上下文） */
    static final int MAX_CONTENT_LENGTH = 2000;

    private final KnowledgeService knowledgeService;

    public SearchKnowledgeTool(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    @Override
    public String name() {
        return "lumina_search_knowledge";
    }

    @Override
    public String title() {
        return "Search Lumina knowledge bases";
    }

    @Override
    public String description() {
        return "Hybrid (vector + keyword) search over the Lumina knowledge bases visible to the caller. "
                + "Returns the most relevant chunks with their scores.";
    }

    @Override
    public String inputSchema() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("query", McpToolSupport.prop("string", "Search query (1-500 characters)"));
        props.put("limit", McpToolSupport.prop("integer", "Max results, 1-20, default " + DEFAULT_LIMIT));
        return McpToolSupport.schema(props, "query");
    }

    @Override
    public String[] requiredPermissions() {
        return new String[]{"knowledge:list"};
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public boolean destructive() {
        return false;
    }

    @Override
    public boolean idempotent() {
        return true;
    }

    @Override
    public boolean openWorld() {
        return false;
    }

    @Override
    public Object call(Map<String, Object> args) {
        String query = stringArg(args, "query");
        if (query == null || query.isBlank()) {
            throw new McpToolException(missing("query"));
        }
        query = query.trim();
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new McpToolException("query exceeds " + MAX_QUERY_LENGTH + " characters");
        }
        Integer limit = intArg(args, "limit", DEFAULT_LIMIT);
        if (limit < 1) {
            throw new McpToolException("limit must be between 1 and " + MAX_LIMIT);
        }
        limit = Math.min(limit, MAX_LIMIT);

        List<Map<String, Object>> hits = knowledgeService.search(query, limit);
        return McpToolSupport.obj("query", query, "results", truncate(hits), "total", hits != null ? hits.size() : 0);
    }

    private static List<Map<String, Object>> truncate(List<Map<String, Object>> hits) {
        if (hits == null) {
            return List.of();
        }
        return hits.stream().map(hit -> {
            Map<String, Object> copy = new LinkedHashMap<>(hit);
            copy.replaceAll((key, value) -> value instanceof String text && text.length() > MAX_CONTENT_LENGTH
                    ? text.substring(0, MAX_CONTENT_LENGTH) : value);
            return copy;
        }).toList();
    }
}
