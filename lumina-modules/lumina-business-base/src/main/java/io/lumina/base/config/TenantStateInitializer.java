package io.lumina.base.config;

import io.lumina.base.service.TenantStateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时同步租户状态缓存
 *
 * <p>认证链路只认 Redis 里的租户状态（{@code tenant:state:{tenantId}}）。升级前创建的租户没有这份缓存，
 * 其用户在重新登录之前无法通过网关认证——所以每次启动以数据库为准全量同步一遍，
 * 也顺带修正绕过服务直接改库造成的偏差。租户数量有限，同步开销可以忽略。
 *
 * <p>同步失败（例如启动时 Redis 尚未就绪）不阻止启动：用户登录时会再次写入租户状态。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantStateInitializer implements ApplicationRunner {

    private final TenantStateService tenantStateService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            tenantStateService.syncAll();
        } catch (Exception e) {
            log.error("启动同步租户状态失败（用户登录时会重新写入）", e);
        }
    }
}
