package io.lumina.base.infrastructure.entity;

import lombok.Data;

/**
 * 用户-授权关联行（只读投影，不对应任何表）
 *
 * <p>身份快照批量刷新时，用一条 SQL 取回"用户 → 角色编码"或"用户 → 权限编码"的映射，
 * 避免逐个用户查询。列别名固定为 {@code userId} / {@code code}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class UserIdentityRow {

    /** 用户 ID */
    private Long userId;

    /** 角色编码或权限编码 */
    private String code;
}
