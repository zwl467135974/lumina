package io.lumina.common.identity;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户身份快照
 *
 * <p>认证链路（网关、单体过滤器）每个请求读取的权威身份：签发 Token 时写进 JWT 的角色和权限只是
 * 签发那一刻的副本，之后角色调整、权限回收、账号停用都要靠这份快照即时生效。
 *
 * <p>存储为 JSON（{@link IdentitySnapshotCodec}），网关与单体共用同一份，键见
 * {@link IdentityCacheKeys#userIdentity(Long)}。TTL 不短于 Token 有效期——快照先于 Token 过期
 * 会让仍然有效的会话被拒。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class UserIdentitySnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 快照格式版本：结构变化时递增，旧版本快照一律按失效处理（要求重新登录） */
    public static final int FORMAT_VERSION = 1;

    private int version = FORMAT_VERSION;

    private Long userId;

    private Long tenantId;

    private String username;

    /** 角色编码 */
    private List<String> roles = new ArrayList<>();

    /** 权限编码 */
    private List<String> permissions = new ArrayList<>();

    /** 账号是否启用：停用后现有 Token 立即失效 */
    private boolean enabled;

    /**
     * 会话下限（epoch 秒）：签发时间（iat）早于它的 JWT 一律视为已撤销。
     * 强制下线、重置密码时抬高；重新登录、刷新快照都保留它，所以被撤销的会话不会"复活"
     */
    private long minIat;

    /** 快照刷新时间（epoch 秒），仅用于排查 */
    private long refreshedAt;

    /** 签发时间是否晚于会话下限（iat 与 minIat 都由服务端时钟产生，比较不受客户端时钟影响） */
    public boolean acceptsTokenIssuedAt(long tokenIatEpochSecond) {
        return tokenIatEpochSecond >= minIat;
    }
}
