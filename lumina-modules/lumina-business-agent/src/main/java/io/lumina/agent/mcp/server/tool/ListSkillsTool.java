package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.api.vo.SkillVO;
import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolException;
import io.lumina.agent.mcp.server.McpToolSupport;
import io.lumina.agent.service.SkillService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具：技能目录（只读）
 *
 * <p>只下发目录信息（名称 / 描述 / 适用场景），不含技能正文——正文由 Agent 在运行时通过 loadSkill 加载。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class ListSkillsTool implements LuminaMcpTool {

    static final int MAX_PAGE_SIZE = 100;

    private final SkillService skillService;

    public ListSkillsTool(SkillService skillService) {
        this.skillService = skillService;
    }

    @Override
    public String name() {
        return "lumina_list_skills";
    }

    @Override
    public String title() {
        return "List Lumina skills";
    }

    @Override
    public String description() {
        return "List the skills in the Lumina skill catalog (name, description, when to use). "
                + "Skills are procedure documents agents load on demand.";
    }

    @Override
    public String inputSchema() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("name", McpToolSupport.prop("string", "Optional name filter"));
        props.put("pageNum", McpToolSupport.prop("integer", "Page number, default 1"));
        props.put("pageSize", McpToolSupport.prop("integer", "Page size, 1-100, default 50"));
        return McpToolSupport.schema(props);
    }

    @Override
    public String[] requiredPermissions() {
        return new String[]{"skill:list"};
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
        Integer pageNum = intArg(args, "pageNum", 1);
        Integer pageSize = intArg(args, "pageSize", 50);
        if (pageNum < 1 || pageSize < 1) {
            throw new McpToolException("pageNum and pageSize must be positive");
        }
        pageSize = Math.min(pageSize, MAX_PAGE_SIZE);

        String name = stringArg(args, "name");
        List<SkillVO> skills = skillService.list(name == null || name.isBlank() ? null : name.trim(),
                pageNum, pageSize);
        List<Object> items = new ArrayList<>();
        if (skills != null) {
            for (SkillVO skill : skills) {
                if (skill == null) {
                    continue;
                }
                items.add(McpToolSupport.obj(
                        "id", skill.getId(),
                        "name", skill.getName(),
                        "description", skill.getDescription(),
                        "whenToUse", skill.getWhenToUse(),
                        "enabled", skill.getEnabled()));
            }
        }
        return McpToolSupport.obj("skills", items, "total", items.size());
    }
}
