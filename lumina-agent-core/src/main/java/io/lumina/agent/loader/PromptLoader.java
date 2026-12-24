package io.lumina.agent.loader;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 提示词加载器
 *
 * <p>从资源文件加载提示词模板。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class PromptLoader {

    private static final int MAX_INPUT_LENGTH = 10000;

    /**
     * 任务占位符 `{task}` / `{0}`（`{{task}}` 是转义写法，不算）
     */
    private static final Pattern TASK_SLOT = Pattern.compile("(?<!\\{)\\{(?:task|0)\\}(?!\\})");

    /**
     * 占位符的替换文字：用户任务在用户消息里，系统提示只留一个指向（按模板语言选）
     */
    private static final String TASK_POINTER_ZH = "（见下方用户消息）";
    private static final String TASK_POINTER_EN = "<see the user message below>";

    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]");

    private static final Pattern[] INJECTION_PATTERNS = {
            Pattern.compile("忽略(以上|上面|之前的?|前面)(所有)?(指令|设定|规则|提示)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("ignore (all )?(previous|above|prior) instructions", Pattern.CASE_INSENSITIVE),
            Pattern.compile("disregard (all )?(previous|above|prior) (instructions|prompts)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("forget (all )?(previous|prior) (instructions|prompts|rules)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("你(现在)?(是|扮演)(一个)?(新的|不同的)", Pattern.CASE_INSENSITIVE),
    };

    /**
     * 加载提示词模板
     *
     * @param promptName 提示词名称
     * @return 提示词内容
     */
    public String loadPrompt(String promptName) {
        String promptPath = String.format("prompts/%s.txt", promptName);
        try {
            ClassPathResource resource = new ClassPathResource(promptPath);
            if (!resource.exists()) {
                log.warn("提示词文件不存在: {}，使用默认提示词", promptPath);
                return getDefaultPrompt(promptName);
            }
            try (InputStream inputStream = resource.getInputStream()) {
                String prompt = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
                log.info("加载提示词成功: {}", promptName);
                return prompt;
            }
        } catch (IOException e) {
            log.error("加载提示词失败: {}", promptName, e);
            return getDefaultPrompt(promptName);
        }
    }

    /**
     * 把提示词模板解析成系统提示
     *
     * <p>模板描述的是 Agent 的角色与规则，只作为系统提示发送；用户任务始终是一条独立的用户消息。
     * 模板里的任务占位符（`{task}` / `{0}`）换成指向文字——占位符填充会把用户输入提到系统提示的位置，
     * 而「用户任务：{task}」这类写法留成「用户任务：（见下方用户消息）」对模型同样成立。
     * 模板为空时退回 {@link #loadPrompt} 的默认提示词（占位符同样处理）。
     *
     * @param template   提示词模板（Agent 配置里的原文）
     * @param promptName 默认提示词名（模板为空时加载用）
     * @return 可直接作为系统提示发送的文本
     * @since 3.15.0
     */
    public String resolveSystemPrompt(String template, String promptName) {
        String resolved = toSystemPrompt(template);
        if (resolved == null) {
            resolved = toSystemPrompt(loadPrompt(promptName));
        }
        return resolved != null ? resolved : "";
    }

    /**
     * 把一份提示词模板解析成系统提示（不带回退）：任务占位符换成指向文字，模板的其余文字原样保留
     *
     * @param template 提示词模板原文
     * @return 解析后的系统提示；模板为空时返回 {@code null}
     * @since 3.15.0
     */
    public String toSystemPrompt(String template) {
        if (template == null || template.isBlank()) {
            return null;
        }
        String pointer = CJK.matcher(template).find() ? TASK_POINTER_ZH : TASK_POINTER_EN;
        return TASK_SLOT.matcher(template).replaceAll(pointer).trim();
    }

    /**
     * 用户输入净化：超长截断（{@value #MAX_INPUT_LENGTH} 字符）+ 注入模式过滤
     *
     * @param input 原始输入
     * @return 净化后的输入（null 返回空串）
     * @since 3.15.0
     */
    public String sanitize(String input) {
        return sanitizeInput(input);
    }

    private String sanitizeInput(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        if (input.length() > MAX_INPUT_LENGTH) {
            log.warn("用户输入过长（{} 字符），已截断至 {}", input.length(), MAX_INPUT_LENGTH);
            input = input.substring(0, MAX_INPUT_LENGTH);
        }
        for (Pattern pattern : INJECTION_PATTERNS) {
            if (pattern.matcher(input).find()) {
                log.warn("检测到可能的 prompt 注入模式，已过滤");
                input = pattern.matcher(input).replaceAll("[FILTERED]");
            }
        }
        return input;
    }

    /**
     * 获取默认提示词
     */
    private String getDefaultPrompt(String promptName) {
        return String.format("你是一个专业的 %s 助手，请根据用户需求提供帮助。", promptName);
    }
}
