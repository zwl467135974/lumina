package io.lumina.agent.security;

import io.lumina.agent.config.LuminaAgentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 配置模板里的工具安全段必须与代码一致（B1 批次 4）
 *
 * <p>默认策略会改变行为，回退要靠改配置。这里把仓库里的两份出厂模板
 * （单体 application.yml、微服务 Nacos 的 agent 配置）读出来，
 * 按 Spring Boot 的绑定规则绑到 {@link LuminaAgentProperties.SecurityConfig}：
 * 默认值是文档承诺的那一组，每个配置键都对应真实字段（防拼写错误悄悄失效），
 * 回退开关在模板里有说明。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ToolSecurityConfigTemplateTest {

    private static final String PREFIX = "lumina.agent.tool.security";

    private static final List<String> TEMPLATES = List.of(
            "lumina-standalone/src/main/resources/application.yml",
            "nacos-config/lumina-agent-service.yaml");

    @Test
    void bothTemplatesShipTheDocumentedDefaultPolicy() throws IOException {
        for (String template : TEMPLATES) {
            LuminaAgentProperties.SecurityConfig config = bind(template);

            assertThat(config.isEnabled()).as(template + " enabled").isTrue();
            assertThat(config.isAskNonReadOnly()).as(template + " ask-non-readonly").isTrue();
            assertThat(config.isReadonlyAutoApprove()).as(template + " readonly-auto-approve").isTrue();
            assertThat(config.isExternalAskNonReadOnly()).as(template + " external-ask-non-readonly").isFalse();
            assertThat(config.getApprovalTimeoutSeconds()).as(template + " approval-timeout-seconds").isEqualTo(120);
            assertThat(config.getDenyTools()).as(template + " deny-tools").isEmpty();
            assertThat(config.getApprovalTools()).as(template + " approval-tools").isEmpty();
            assertThat(config.getApproverUserIds()).as(template + " approver-user-ids").isEmpty();
            assertThat(config.getReadonlyTools()).as(template + " readonly-tools").isEmpty();
        }
    }

    @Test
    void everyTemplateKeyIsARealSetting() throws IOException {
        Set<String> fields = Set.of("enabled", "denytools", "approvaltools", "approvaltimeoutseconds",
                "approveruserids", "asknonreadonly", "externalasknonreadonly", "readonlyautoapprove", "readonlytools");
        Set<String> declared = java.util.Arrays.stream(LuminaAgentProperties.SecurityConfig.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()) && !field.isSynthetic())
                .map(Field::getName)
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        assertThat(declared).isEqualTo(fields);

        for (String template : TEMPLATES) {
            for (String key : section(template).keySet()) {
                assertThat(fields).as(template + " 里的配置键 " + key + " 没有对应字段").contains(key.replace("-", ""));
            }
        }
    }

    @Test
    void bothTemplatesExplainTheRollbackSwitch() throws IOException {
        for (String template : TEMPLATES) {
            String content = Files.readString(repoFile(template), StandardCharsets.UTF_8);

            assertThat(content).as(template + " 缺少回退说明").contains("ask-non-readonly=false");
            assertThat(content).as(template + " 未说明非交互入口不受默认确认影响").contains("OpenAI 兼容");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(String template) throws IOException {
        Map<String, Object> root;
        try (InputStream in = Files.newInputStream(repoFile(template))) {
            root = new Yaml().load(in);
        }
        Map<String, Object> lumina = (Map<String, Object>) root.get("lumina");
        Map<String, Object> agent = (Map<String, Object>) lumina.get("agent");
        Map<String, Object> tool = (Map<String, Object>) agent.get("tool");
        Map<String, Object> security = (Map<String, Object>) tool.get("security");
        assertThat(security).as(template + " 缺少 " + PREFIX + " 配置段").isNotEmpty();
        return security;
    }

    private static LuminaAgentProperties.SecurityConfig bind(String template) throws IOException {
        Map<String, Object> flat = new LinkedHashMap<>();
        section(template).forEach((key, value) -> flat.put(PREFIX + "." + key, value));
        Binder binder = new Binder(List.of(new MapConfigurationPropertySource(flat)),
                new PropertySourcesPlaceholdersResolver(new StandardEnvironment()));
        return binder.bind(PREFIX, Bindable.of(LuminaAgentProperties.SecurityConfig.class)).get();
    }

    /** 从模块目录向上找到仓库根 */
    private static Path repoFile(String relative) {
        Path dir = Paths.get("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库内的 " + relative);
    }
}
