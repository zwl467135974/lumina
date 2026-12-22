package io.lumina.agent.security;

import io.lumina.agent.mcp.server.LuminaMcpServerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.server.PathContainer;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关路由必须覆盖全部后端端点
 *
 * <p>微服务模式下请求只经网关到达业务服务，网关 {@code nacos-config/lumina-gateway.yaml} 里没有的路径
 * 就是 404。v3.15 之前技能管理、Agent 模板、推理追踪、模型定价四类端点都不在路由表里——
 * 它们不在 {@code /api/v1/agents/**} 之内，前端对应页面经网关全部打不开。
 * 单体模式不走网关，所以只在微服务模式下暴露。
 *
 * <p>这里把仓库里的网关路由表与三个业务模块的每个端点逐一对账。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class GatewayRouteCoverageTest {

    private static final String GATEWAY_CONFIG = "nacos-config/lumina-gateway.yaml";

    private static final List<String> CONTROLLER_PACKAGES = List.of(
            "io.lumina.agent.api.controller",
            "io.lumina.base.api.controller",
            "io.lumina.notification.api.controller");

    private static final Pattern PATH_VARIABLE = Pattern.compile("\\{[^/]+}");

    @Test
    void everyEndpointIsReachableThroughTheGateway() throws IOException {
        List<String> predicates = gatewayPathPredicates();
        assertThat(predicates).as("网关路由表读取异常").hasSizeGreaterThan(20);
        PathPatternParser parser = new PathPatternParser();
        List<PathPattern> routes = predicates.stream().map(parser::parse).toList();

        List<String> unrouted = new ArrayList<>();
        int endpointCount = 0;
        for (String pkg : CONTROLLER_PACKAGES) {
            ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
            scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
            for (BeanDefinition definition : scanner.findCandidateComponents(pkg)) {
                Class<?> controller = loadClass(definition.getBeanClassName());
                RequestMapping classMapping = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
                String[] basePaths = classMapping != null && classMapping.path().length > 0
                        ? classMapping.path() : new String[]{""};
                for (Method endpoint : controller.getDeclaredMethods()) {
                    RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(endpoint, RequestMapping.class);
                    if (mapping == null || !Modifier.isPublic(endpoint.getModifiers())) {
                        continue;
                    }
                    String[] methodPaths = mapping.path().length > 0 ? mapping.path() : new String[]{""};
                    for (String base : basePaths) {
                        for (String methodPath : methodPaths) {
                            endpointCount++;
                            String path = PATH_VARIABLE.matcher(base + methodPath).replaceAll("1");
                            if (routes.stream().noneMatch(route -> route.matches(PathContainer.parsePath(path)))) {
                                unrouted.add(controller.getSimpleName() + "#" + endpoint.getName()
                                        + " " + List.of(mapping.method()).stream().map(Enum::name).sorted().toList()
                                        + " " + path);
                            }
                        }
                    }
                }
            }
        }

        assertThat(endpointCount).as("扫描到的端点数量异常，classpath 可能有问题").isGreaterThan(150);
        assertThat(unrouted)
                .as("微服务模式下这些端点经网关不可达（404）：请在 " + GATEWAY_CONFIG + " 补路由")
                .isEmpty();
    }

    /**
     * MCP Server 端点是原生 Servlet，不在 Controller 扫描范围内，上面的对账覆盖不到它：
     * 路由缺失是 404，JWT 白名单缺失则会被 JwtAuthentication 当成需要登录的页面接口（401），
     * 两种情况 MCP 客户端都连不上。
     */
    @Test
    void mcpServerEndpointIsRoutedAndSkipsJwtAuthentication() throws IOException {
        String endpoint = new LuminaMcpServerProperties().getEndpoint();
        PathPatternParser parser = new PathPatternParser();
        List<PathPattern> routes = gatewayPathPredicates().stream().map(parser::parse).toList();

        assertThat(routes.stream().anyMatch(route -> route.matches(PathContainer.parsePath(endpoint))))
                .as("网关路由表里没有 MCP Server 端点 %s 的路由", endpoint).isTrue();
        assertThat(gatewayWhitelist())
                .as("%s 不在 JWT 白名单里：它只接受 sk- API Token，由 ApiTokenAuthGlobalFilter 校验", endpoint)
                .contains(endpoint);
    }

    /**
     * IM 平台回调是服务器到服务器的调用，没有登录态：网关必须跳过 JWT，否则钉钉 / 企微 / 飞书的回调
     * 一律 401（企微配置回调地址时直接报"URL验证失败"）。访问控制由适配器验签解密承担。
     */
    @Test
    void channelCallbackSkipsJwtAuthentication() throws IOException {
        assertThat(gatewayWhitelist())
                .as("IM 通道回调 /api/v1/public/channels/** 不在 JWT 白名单里")
                .contains("/api/v1/public/channels/**");
    }

    @SuppressWarnings("unchecked")
    private static List<String> gatewayWhitelist() throws IOException {
        Map<String, Object> config;
        try (InputStream in = Files.newInputStream(gatewayConfigFile())) {
            config = new Yaml().load(in);
        }
        Map<String, Object> lumina = (Map<String, Object>) config.get("lumina");
        Map<String, Object> whitelist = (Map<String, Object>) lumina.get("whitelist");
        return whitelist == null || whitelist.get("paths") == null ? List.of()
                : (List<String>) whitelist.get("paths");
    }

    /** 路由表里全部 Path 断言的模式（简写与展开两种写法都支持） */
    @SuppressWarnings("unchecked")
    private static List<String> gatewayPathPredicates() throws IOException {
        Map<String, Object> config;
        try (InputStream in = Files.newInputStream(gatewayConfigFile())) {
            config = new Yaml().load(in);
        }
        Map<String, Object> spring = (Map<String, Object>) config.get("spring");
        Map<String, Object> cloud = (Map<String, Object>) spring.get("cloud");
        Map<String, Object> gateway = (Map<String, Object>) cloud.get("gateway");
        List<Object> routes = (List<Object>) gateway.get("routes");

        List<String> patterns = new ArrayList<>();
        for (Object route : routes) {
            List<Object> predicates = (List<Object>) ((Map<String, Object>) route).get("predicates");
            for (Object predicate : predicates) {
                String text;
                if (predicate instanceof Map<?, ?> expanded) {
                    text = "Path=" + ((Map<String, Object>) expanded.get("_args")).get("patterns");
                } else {
                    text = predicate.toString();
                }
                if (!text.startsWith("Path=")) {
                    continue;
                }
                for (String pattern : text.substring("Path=".length()).split(",")) {
                    patterns.add(pattern.trim());
                }
            }
        }
        return patterns;
    }

    /** 从模块目录向上找到仓库根，读取仓库内的网关路由表 */
    private static Path gatewayConfigFile() {
        Path dir = Paths.get("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve(GATEWAY_CONFIG);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到 " + GATEWAY_CONFIG + "，请确认测试的工作目录位于仓库内");
    }

    private static Class<?> loadClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
