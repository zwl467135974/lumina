package io.lumina.common.identity;

import io.lumina.common.core.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * IdentitySnapshotCodec 与快照模型单元测试
 *
 * <p>快照以 JSON 存放在 Redis、由可能不同版本的服务读写：未知字段必须忽略、坏数据必须返回 null、
 * 集合字段反序列化后必须可修改（默认值不能是不可变集合，否则 Jackson 就地写入会抛异常）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class IdentitySnapshotCodecTest {

    @Test
    void snapshotRoundTrips() {
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(10L);
        snapshot.setTenantId(5L);
        snapshot.setUsername("alice");
        snapshot.setRoles(List.of("TENANT_ADMIN", "TENANT_USER"));
        snapshot.setPermissions(List.of("agent:list", "agent:execute"));
        snapshot.setEnabled(true);
        snapshot.setMinIat(1_800_000_000L);
        snapshot.setRefreshedAt(1_800_000_001L);

        UserIdentitySnapshot restored = IdentitySnapshotCodec.read(IdentitySnapshotCodec.write(snapshot),
                UserIdentitySnapshot.class);

        assertThat(restored).usingRecursiveComparison().isEqualTo(snapshot);
        assertThat(restored.getVersion()).isEqualTo(UserIdentitySnapshot.FORMAT_VERSION);
    }

    @Test
    void deserializedCollectionsAreMutableAndDefaultsAreNotEmptyImmutable() {
        UserIdentitySnapshot restored = IdentitySnapshotCodec.read("{\"userId\":10,\"roles\":[\"A\"]}",
                UserIdentitySnapshot.class);

        restored.getRoles().add("B");
        restored.getPermissions().add("p");
        restored.getRoles().clear();

        assertThat(restored.getPermissions()).containsExactly("p");
        assertThat(restored.getRoles()).isEmpty();
        // 缺省字段：停用、无会话下限——缺少 enabled 的快照不会被误当成启用
        assertThat(restored.isEnabled()).isFalse();
        assertThat(restored.getMinIat()).isZero();
    }

    @Test
    void unknownFieldsFromANewerWriterAreIgnored() {
        UserIdentitySnapshot restored = IdentitySnapshotCodec.read(
                "{\"version\":1,\"userId\":10,\"enabled\":true,\"somethingNew\":[1,2,3]}", UserIdentitySnapshot.class);

        assertThat(restored.getUserId()).isEqualTo(10L);
        assertThat(restored.isEnabled()).isTrue();
    }

    @Test
    void blankOrMalformedJsonReadsAsNull() {
        assertThat(IdentitySnapshotCodec.read(null, UserIdentitySnapshot.class)).isNull();
        assertThat(IdentitySnapshotCodec.read("   ", UserIdentitySnapshot.class)).isNull();
        assertThat(IdentitySnapshotCodec.read("{broken", UserIdentitySnapshot.class)).isNull();
        assertThat(IdentitySnapshotCodec.read("\"just a string\"", UserIdentitySnapshot.class)).isNull();
    }

    @Test
    void aSnapshotWithoutAUserIdIsRejectedByThePolicy() {
        // 租户状态的 JSON 被错放进了身份快照的位置：字段部分重叠，能解析但没有 userId——判定必须拒绝它
        TenantState state = new TenantState();
        state.setTenantId(5L);
        state.setEnabled(true);

        UserIdentitySnapshot parsed = IdentitySnapshotCodec.read(IdentitySnapshotCodec.write(state), UserIdentitySnapshot.class);

        assertThat(parsed).isNotNull();
        assertThat(parsed.getUserId()).isNull();
        assertThat(IdentityRevocationPolicy.evaluateSession(1L,
                new IdentityRevocationPolicy.Evidence(true, false, IdentitySnapshotCodec.write(state), null), true)
                .getErrorCode()).isEqualTo(ErrorCode.SESSION_REVOKED);
    }

    @Test
    void tenantStateExpiryIsOptionalAndExclusiveAtTheBoundary() {
        TenantState state = new TenantState();
        state.setTenantId(5L);
        state.setEnabled(true);
        state.setExpireTime(1_000L);

        TenantState restored = IdentitySnapshotCodec.read(IdentitySnapshotCodec.write(state), TenantState.class);

        assertThat(restored.isUsableAt(999L)).isTrue();
        assertThat(restored.isUsableAt(1_000L)).isFalse();
        assertThat(restored.getExpireTime()).isEqualTo(1_000L);

        TenantState perpetual = IdentitySnapshotCodec.read("{\"tenantId\":5,\"enabled\":true}", TenantState.class);
        assertThat(perpetual.getExpireTime()).isNull();
        assertThat(perpetual.isUsableAt(Long.MAX_VALUE / 2)).isTrue();
    }

    @Test
    void keysAreSharedByEveryReader() {
        assertThat(IdentityCacheKeys.userIdentity(10L)).isEqualTo("user:identity:10");
        assertThat(IdentityCacheKeys.tenantState(5L)).isEqualTo("tenant:state:5");
        assertThat(IdentityCacheKeys.tokenBlacklist("abc")).isEqualTo("token:blacklist:abc");
    }

    @Test
    void unserializableValueFailsLoudly() {
        Object broken = new Object() {
            public String getValue() {
                throw new IllegalStateException("boom");
            }
        };

        assertThatThrownBy(() -> IdentitySnapshotCodec.write(broken)).isInstanceOf(IllegalStateException.class);
    }
}
