package io.lumina.agent.domain.enums;

import lombok.Getter;

/**
 * 工具调用审批状态枚举
 *
 * <p>状态单向流转：PENDING → APPROVED / REJECTED / EXPIRED，同一记录只允许一个终态生效。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Getter
public enum ToolApprovalStatusEnum {

    /**
     * 待确认
     */
    PENDING("待确认"),

    /**
     * 已批准
     */
    APPROVED("已批准"),

    /**
     * 已拒绝
     */
    REJECTED("已拒绝"),

    /**
     * 已超时（含等待被取消）
     */
    EXPIRED("已超时");

    /**
     * 状态描述
     */
    private final String description;

    ToolApprovalStatusEnum(String description) {
        this.description = description;
    }

    /**
     * 按名称解析
     *
     * @param name 状态名称
     * @return 对应的枚举；未知或为空时返回 null
     */
    public static ToolApprovalStatusEnum of(String name) {
        for (ToolApprovalStatusEnum status : values()) {
            if (status.name().equals(name)) {
                return status;
            }
        }
        return null;
    }
}
