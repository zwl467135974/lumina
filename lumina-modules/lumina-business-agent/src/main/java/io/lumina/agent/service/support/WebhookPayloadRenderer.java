package io.lumina.agent.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Webhook 报文模板渲染：把入站报文 / 请求头填进触发器创建人写好的模板
 *
 * <p>只做占位符替换，不执行任何表达式——模板由持 {@code agent:trigger} 权限的人编写，报文来自外部系统，
 * 渲染结果作为数据进入任务输入。占位符：
 * <ul>
 *   <li>{@code {{payload}}}：原始报文</li>
 *   <li>{@code {{payload.a.b}}} / {@code {{payload.items[0].id}}}：JSON 报文里的字段（报文不是 JSON 或路径不存在时为空）</li>
 *   <li>{@code {{header.X-Event}}}：请求头</li>
 *   <li>{@code {{timestamp}}}：接收时间（ISO-8601）</li>
 * </ul>
 * 未知的占位符原样保留，便于在创建时校验出来。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class WebhookPayloadRenderer {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.\\[\\]\\-]+)\\s*}}");

    private static final Pattern PATH_SEGMENT = Pattern.compile("^([A-Za-z0-9_\\-]+)(?:\\[(\\d+)])?$");

    private final ObjectMapper objectMapper;

    public WebhookPayloadRenderer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 模板里的占位符是否都认识（创建 / 修改触发器时校验）
     *
     * @return 第一个不认识的占位符；全部认识返回 null
     */
    public String firstUnknownPlaceholder(String template) {
        if (template == null || template.isBlank()) {
            return null;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            if (!isKnown(matcher.group(1))) {
                return matcher.group();
            }
        }
        return null;
    }

    public String render(String template, String payload, Map<String, String> headers, Instant receivedAt) {
        if (template == null || template.isBlank()) {
            return payload;
        }
        JsonNode json = parse(payload);
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder(template.length() + 64);
        while (matcher.find()) {
            // 不认识的占位符不调用 appendReplacement：它随前后的原文一起原样留下
            if (isKnown(matcher.group(1))) {
                matcher.appendReplacement(out, Matcher.quoteReplacement(
                        resolve(matcher.group(1), payload, json, headers, receivedAt)));
            }
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** 占位符是否认识：{@code payload} / {@code timestamp} / {@code header.<非空>} / {@code payload.<每段都是合法路径段>} */
    private boolean isKnown(String name) {
        if (name.equals("payload") || name.equals("timestamp")) {
            return true;
        }
        if (name.startsWith("header.")) {
            return name.length() > "header.".length();
        }
        if (!name.startsWith("payload.")) {
            return false;
        }
        // 残缺的路径（{{payload.}}、{{payload.a.}}、{{payload.items[0}}）在创建时就要报出来
        for (String segment : name.substring("payload.".length()).split("\\.", -1)) {
            if (!PATH_SEGMENT.matcher(segment).matches()) {
                return false;
            }
        }
        return true;
    }

    private String resolve(String name, String payload, JsonNode json, Map<String, String> headers, Instant receivedAt) {
        if (name.equals("payload")) {
            return payload;
        }
        if (name.equals("timestamp")) {
            return receivedAt.toString();
        }
        if (name.startsWith("header.")) {
            String value = headers == null ? null : headers.get(name.substring("header.".length()).toLowerCase());
            return value != null ? value : "";
        }
        return textAt(json, name.substring("payload.".length()));
    }

    /** 按点分路径（可带下标）取值；取不到返回空串 */
    private String textAt(JsonNode json, String path) {
        if (json == null || json.isMissingNode() || json.isNull()) {
            return "";
        }
        JsonNode current = json;
        for (String segment : path.split("\\.")) {
            Matcher matcher = PATH_SEGMENT.matcher(segment);
            if (!matcher.matches()) {
                return "";
            }
            current = current.get(matcher.group(1));
            if (matcher.group(2) != null && current != null && current.isArray()) {
                int index = Integer.parseInt(matcher.group(2));
                current = index < current.size() ? current.get(index) : null;
            }
            if (current == null || current.isNull()) {
                return "";
            }
        }
        return current.isValueNode() ? current.asText() : current.toString();
    }

    private JsonNode parse(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(payload);
        } catch (Exception e) {
            // 报文不是 JSON（表单、纯文本）：按路径取值的一律为空，{{payload}} 仍是原文
            return null;
        }
    }
}
