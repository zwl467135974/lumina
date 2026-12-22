package io.lumina.agent.security;

import io.lumina.common.annotation.RequirePermission;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Controller 权限注解回归测试
 *
 * <p>回归历史 bug P0-2（Agent 模块 Controller 无权限控制）及其后续：注解写了，但拦截器只拦
 * {@code /api/v1/base/**}，注解从未被执行（v3.15 修复）。拦截器生效后，"每个端点都声明了权限"
 * 才真正有意义，所以这里扫描包里的全部 Controller，逐个端点检查，不再维护手工清单
 * （旧清单漏了后来新增的 7 个 Controller）。
 *
 * <p>豁免只剩按属主校验的两类（文件、长期记忆）；v3.15 之前连 OpenAI 兼容与 A2A 也在豁免名单里，
 * 理由是"由网关认证"——但网关认证后注入的身份头根本没人读取，等于匿名执行。
 *
 * @author Lumina Team
 * @since 3.6.0
 */
class ControllerPermissionTest {

    private static final String CONTROLLER_PACKAGE = "io.lumina.agent.api.controller";

    /**
     * 豁免：不设权限注解的 Controller，新增豁免必须写明由哪一层负责访问控制
     */
    private static final Set<String> EXEMPT = Set.of(
            "FileController",            // 文件：按属主与租户校验
            "LongTermMemoryController",  // 长期记忆：按 Agent 归属校验
            "PublicShareController",     // 公开分享：凭分享 token 访问，服务层校验 token/启用/过期/租户并限频，强制 PLAN 模式
            "WebhookTriggerController",   // Webhook 入站：凭触发器签名密钥访问，服务层校验 HMAC/时间窗/nonce 防重放/启用/租户并限频
            "ChannelCallbackController"   // IM 通道回调：凭平台签名 / 加密访问，适配器验签解密，服务层校验启用/租户并去重限频
    );

    private static List<Class<?>> controllerClasses() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        return scanner.findCandidateComponents(CONTROLLER_PACKAGE).stream()
                .sorted(Comparator.comparing(BeanDefinition::getBeanClassName))
                .<Class<?>>map(definition -> {
                    try {
                        return Class.forName(((AnnotatedBeanDefinition) definition).getBeanClassName());
                    } catch (ClassNotFoundException e) {
                        throw new IllegalStateException(e);
                    }
                })
                .toList();
    }

    /** Controller 里的端点方法（带任意 *Mapping 注解的 public 方法） */
    private static List<Method> endpointMethods(Class<?> controller) {
        return Arrays.stream(controller.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .filter(method -> AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class))
                .toList();
    }

    /** 端点生效的权限码：方法级优先，其次类级 */
    static List<String> effectivePermissions(Class<?> controller, Method endpoint) {
        String[] methodLevel = permissionCodes(endpoint);
        if (methodLevel != null) {
            return List.of(methodLevel);
        }
        String[] classLevel = permissionCodes(controller);
        return classLevel != null ? List.of(classLevel) : List.of();
    }

    private static String[] permissionCodes(AnnotatedElement element) {
        RequirePermission annotation = AnnotatedElementUtils.findMergedAnnotation(element, RequirePermission.class);
        return annotation != null ? annotation.value() : null;
    }

    @Test
    void everyNonExemptEndpointDeclaresAPermission() {
        List<String> violations = new ArrayList<>();
        int controllerCount = 0;
        int endpointCount = 0;
        for (Class<?> controller : controllerClasses()) {
            String name = controller.getSimpleName();
            if (EXEMPT.contains(name)) {
                continue;
            }
            controllerCount++;
            for (Method endpoint : endpointMethods(controller)) {
                endpointCount++;
                if (effectivePermissions(controller, endpoint).isEmpty()) {
                    violations.add(name + "#" + endpoint.getName());
                }
            }
        }

        assertThat(controllerCount).as("扫描到的 Controller 数量异常，classpath 可能有问题").isGreaterThan(15);
        assertThat(endpointCount).as("扫描到的端点数量异常，classpath 可能有问题").isGreaterThan(100);
        assertThat(violations)
                .as("以下端点没有声明权限；确实不需要的，请加入 EXEMPT 并写明由哪一层负责访问控制")
                .isEmpty();
    }

    /**
     * 读语义却用 POST 的端点，豁免"写端点必须有写权限"的检查
     */
    private static final Set<String> READ_ONLY_POST = Set.of("KnowledgeController#search");

    @Test
    void everyMutatingEndpointRequiresAWriteLevelPermission() {
        List<String> violations = new ArrayList<>();
        for (Class<?> controller : controllerClasses()) {
            if (EXEMPT.contains(controller.getSimpleName())) {
                continue;
            }
            for (Method endpoint : endpointMethods(controller)) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(endpoint, RequestMapping.class);
                RequestMethod[] httpMethods = mapping.method();
                boolean mutating = httpMethods.length == 0
                        || Arrays.stream(httpMethods).anyMatch(method -> method != RequestMethod.GET);
                if (!mutating) {
                    continue;
                }
                List<String> permissions = effectivePermissions(controller, endpoint);
                String endpointId = controller.getSimpleName() + "#" + endpoint.getName();
                boolean hasWritePermission = permissions.stream().anyMatch(code -> !isReadCode(code));
                if (!hasWritePermission && !READ_ONLY_POST.contains(endpointId)) {
                    violations.add(endpointId + " -> " + permissions);
                }
            }
        }

        assertThat(violations)
                .as("写端点只声明了页面级的查看权限，等于能看就能改、能删；请改成方法级的写权限")
                .isEmpty();
    }

    /** 页面级的查看权限码 */
    private static boolean isReadCode(String code) {
        return code.endsWith(":list") || code.endsWith(":view");
    }

    @Test
    void toolDefinitionsAreReferenceDataForTheAgentFormNotMonitoringData() {
        Class<?> controller = toolMonitorControllerClass();
        Method tools = Arrays.stream(controller.getDeclaredMethods())
                .filter(method -> method.getName().equals("tools"))
                .findFirst()
                .orElseThrow();

        // 类级别是 monitor，方法级别必须覆盖成 agent:list，否则租户管理员打不开 Agent 表单的工具选择
        assertThat(effectivePermissions(controller, tools)).containsExactly("agent:list");
    }

    @Test
    void executionEndpointsAcceptTheApiTokenDefaultScope() {
        Class<?> controller = agentControllerClass();
        Set<String> executionEndpoints = Set.of("executeAgent", "submitAgentTask", "getAgentTask",
                "streamAgentTask", "pageAgentTasks", "cancelAgentTask", "submitBatchTask", "listBatchChildren",
                "cancelBatchTask", "executeAgentMultimodal", "executeAgentStream",
                "executeAgentMultimodalStream", "chat");

        for (Method endpoint : endpointMethods(controller)) {
            List<String> permissions = effectivePermissions(controller, endpoint);
            if (executionEndpoints.contains(endpoint.getName())) {
                assertThat(permissions)
                        .as("执行类端点 %s 应接受 agent:execute（API Token 的默认 scope）", endpoint.getName())
                        .contains("agent:execute");
            } else if (!endpoint.getName().equals("exportBundle")) {
                // 管理类端点不能因为执行权限而放开
                assertThat(permissions)
                        .as("管理类端点 %s 不应接受 agent:execute", endpoint.getName())
                        .doesNotContain("agent:execute");
            }
        }
    }

    @Test
    void conversationSpeechAndToolUsageAcceptExecuteScope() {
        for (String name : List.of("ConversationController", "SpeechController", "ToolUsageController")) {
            Class<?> controller = controllerClass(name);
            for (Method endpoint : endpointMethods(controller)) {
                assertThat(effectivePermissions(controller, endpoint))
                        .as("%s#%s 随对话产生，应接受 agent:execute", name, endpoint.getName())
                        .contains("agent:execute", "agent:list");
            }
        }
    }

    @Test
    void openProtocolEndpointsRequireTheExecuteScope() {
        // API Token 的默认 scope 是 agent:execute；没有它的 Token 既不能发现也不能执行 Agent
        for (String name : List.of("OpenAiCompatController", "A2aController", "AgUiController")) {
            Class<?> controller = controllerClass(name);
            assertThat(endpointMethods(controller)).as("%s 的端点数量异常", name).isNotEmpty();
            for (Method endpoint : endpointMethods(controller)) {
                assertThat(effectivePermissions(controller, endpoint))
                        .as("%s#%s 应声明 agent:execute", name, endpoint.getName())
                        .containsExactly("agent:execute");
            }
        }
    }

    private static Class<?> toolMonitorControllerClass() {
        return controllerClass("ToolMonitorController");
    }

    private static Class<?> agentControllerClass() {
        return controllerClass("AgentController");
    }

    private static Class<?> controllerClass(String simpleName) {
        try {
            return Class.forName(CONTROLLER_PACKAGE + "." + simpleName);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
