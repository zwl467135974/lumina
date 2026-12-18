package io.lumina.agent.tool;

import java.lang.annotation.*;

/**
 * Agent 工具注解
 *
 * <p>标注在方法上，表示该方法是一个 Agent 可调用的工具。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AgentTool {

    /**
     * 工具名称
     */
    String name();

    /**
     * 工具描述
     */
    String description() default "";

    /**
     * 工具分类
     */
    String category() default "default";

    /**
     * 是否启用
     */
    boolean enabled() default true;

    /**
     * 是否只读（v3.15.0）：true 表示该工具不产生副作用（不写数据、不对外发起有副作用的请求）
     *
     * <p>只读性在工具源头声明：扫描注册时写入 {@link ToolDefinition#getReadOnlyHint()}，
     * 作为只读分级（PLAN 会话模式放行、审批豁免）的判定输入。默认 false 表示未声明，
     * 按"不可证明只读"处理。
     */
    boolean readOnly() default false;
}
