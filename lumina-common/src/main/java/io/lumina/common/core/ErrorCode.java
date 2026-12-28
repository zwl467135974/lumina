package io.lumina.common.core;

import lombok.Getter;

/**
 * 统一错误码
 *
 * <p>业务错误码分段规划：
 * <ul>
 *   <li>通用：200/400/401/403/404/409/500（与 HTTP 状态码一致）</li>
 *   <li>认证：1000-1999</li>
 *   <li>用户：10000-10999</li>
 *   <li>角色：11000-11999</li>
 *   <li>权限：12000-12999</li>
 *   <li>租户：13000-13999</li>
 *   <li>字典：14000-14999</li>
 *   <li>Agent：20000-20999</li>
 * </ul>
 *
 * <p>Agent 体系扩展段（v3.10+ 补充）：
 * <ul>
 *   <li>Agent 扩展：20000-20999（Agent/Tool/Prompt/Trace）</li>
 *   <li>LLM Provider：22000-22999（含 Model）</li>
 *   <li>RAG：31000-31999（含 OCR）</li>
 *   <li>MCP：34000-34999（含配置）</li>
 * </ul>
 *
 * <p>每个错误码包含：{@link #httpStatus}（HTTP 状态码，用于响应 R.code）、
 * {@link #code}（业务错误码，用于前端精确处理，对应 R.errCode）、{@link #message}（默认消息）。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Getter
public enum ErrorCode {

    // ==================== 通用 ====================
    SUCCESS(200, 200, "操作成功"),
    BAD_REQUEST(400, 400, "请求参数错误"),
    UNAUTHORIZED(401, 401, "未授权"),
    FORBIDDEN(403, 403, "无访问权限"),
    NOT_FOUND(404, 404, "资源不存在"),
    REQUEST_TIMEOUT(408, 408, "请求超时"),
    CONFLICT(409, 409, "资源冲突"),
    TOO_MANY_REQUESTS(429, 429, "请求过于频繁"),
    INTERNAL_ERROR(500, 500, "系统内部错误"),
    SERVICE_UNAVAILABLE(503, 503, "服务暂不可用，请稍后重试"),

    // ==================== 认证 1000-1999 ====================
    TOKEN_INVALID(401, 1001, "Token 无效或已过期"),
    TOKEN_MISSING(401, 1002, "未提供有效的 Token"),
    LOGIN_FAILED(400, 1003, "用户名或密码错误"),
    REFRESH_TOKEN_INVALID(401, 1004, "刷新令牌无效"),
    SESSION_REVOKED(401, 1005, "会话已失效，请重新登录"),
    SESSION_ACCOUNT_DISABLED(401, 1006, "账号已被停用"),
    /** 与 {@link #CONFLICT} 同状态码，供幂等护栏区分"重复提交"与其它冲突 */
    DUPLICATE_REQUEST(409, 1007, "请求正在处理中，请勿重复提交"),
    API_TOKEN_SCOPE_EXCEEDS_OWNER(403, 1008, "Token 权限范围不能超过你自己的权限"),

    // ==================== 用户 10000-10999 ====================
    USER_NOT_FOUND(404, 10001, "用户不存在"),
    USER_ALREADY_EXISTS(409, 10002, "用户已存在"),
    USERNAME_EXISTS(409, 10003, "用户名已存在"),
    USER_DISABLED(403, 10004, "用户已禁用"),
    PASSWORD_ERROR(400, 10005, "密码错误"),
    PASSWORD_RESET_FAILED(400, 10006, "密码重置失败"),
    USER_IS_ADMIN(403, 10007, "不能操作系统管理员账户"),
    PASSWORD_NOT_MATCH(400, 10008, "两次输入的密码不一致"),
    USER_LOCKED(403, 10009, "账号已被锁定，请稍后重试"),

    // ==================== 角色 11000-11999 ====================
    ROLE_NOT_FOUND(404, 11001, "角色不存在"),
    ROLE_ALREADY_EXISTS(409, 11002, "角色已存在"),
    ROLE_IN_USE(409, 11003, "角色正在使用中，无法删除"),
    ROLE_ASSIGNED_FAILED(400, 11004, "角色分配失败"),
    SYSTEM_ROLE_PROTECTED(403, 11005, "不能修改或删除系统角色"),
    ROLE_NOT_IN_TENANT(400, 11006, "角色不属于当前租户"),

    // ==================== 权限 12000-12999 ====================
    PERMISSION_NOT_FOUND(404, 12001, "权限不存在"),
    PERMISSION_ALREADY_EXISTS(409, 12002, "权限已存在"),
    PERMISSION_DENIED(403, 12003, "权限不足"),
    PERMISSION_ASSIGNED_FAILED(400, 12004, "权限分配失败"),

    // ==================== 租户 13000-13999 ====================
    TENANT_NOT_FOUND(404, 13001, "租户不存在"),
    TENANT_ALREADY_EXISTS(409, 13002, "租户已存在"),
    TENANT_DISABLED(403, 13003, "租户已禁用"),
    TENANT_IN_USE(409, 13004, "租户下存在用户，无法删除"),
    TENANT_EXPIRED(403, 13005, "租户已到期"),
    TENANT_CODE_INVALID(400, 13006, "租户编码不合法"),
    TENANT_NOT_IDENTIFIED(400, 13007, "无法识别租户，请填写租户编码"),

    // ==================== 字典 14000-14999 ====================
    DICT_TYPE_NOT_FOUND(404, 14001, "字典类型不存在"),
    DICT_TYPE_ALREADY_EXISTS(409, 14002, "字典类型已存在"),
    DICT_ITEM_NOT_FOUND(404, 14003, "字典项不存在"),

    // ==================== Agent 20000-20999 ====================
    AGENT_NOT_FOUND(404, 20001, "Agent 不存在"),
    AGENT_NOT_ACTIVE(400, 20002, "Agent 未启用"),
    AGENT_EXECUTE_FAILED(500, 20003, "Agent 执行失败"),
    AGENT_CONFIG_ERROR(500, 20004, "Agent 配置错误"),
    AGENT_TASK_EMPTY(400, 20005, "任务描述不能为空"),
    AGENT_RATE_LIMITED(429, 20006, "Agent 请求过于频繁，请稍后重试"),
    AGENT_CONCURRENT_LIMITED(429, 20010, "Agent 并发数已达上限，请稍后重试"),
    AGENT_INPUT_DENIED(403, 20011, "用户输入被生命周期钩子拒绝"),
    BUDGET_EXCEEDED(403, 20007, "预算已耗尽，执行被拒绝"),
    BUDGET_RULE_NOT_FOUND(404, 20008, "预算规则不存在"),
    AGENT_SHARE_NOT_FOUND(404, 20070, "分享链接不存在或已失效"),
    AGENT_SHARE_UNAVAILABLE(403, 20071, "分享链接不可用"),
    AGENT_SHARE_EXPIRED(410, 20072, "分享链接已过期"),
    AGENT_SHARE_RATE_LIMITED(429, 20073, "分享链接访问过于频繁，请稍后重试"),
    AGENT_DRAFT(400, 20012, "Agent 尚未激活（生命周期状态 DRAFT）"),
    AGENT_SUSPENDED(403, 20013, "Agent 已暂停（生命周期状态 SUSPENDED）"),
    AGENT_RETIRED(403, 20014, "Agent 已退役（生命周期状态 RETIRED）"),
    AGENT_LIFECYCLE_TRANSITION_INVALID(400, 20015, "不允许的生命周期状态转换"),
    AGENT_CREDENTIAL_NOT_FOUND(404, 20080, "Agent 凭据不存在"),
    AGENT_CREDENTIAL_INVALID_SCOPE(400, 20081, "凭据权限范围超出限制（仅支持 agent:execute）"),
    AGENT_TRIGGER_TYPE_INVALID(400, 20082, "触发器类型与参数不匹配"),
    AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED(401, 20083, "Webhook 签名无效或已过期"),
    AGENT_TRIGGER_WEBHOOK_REPLAYED(409, 20084, "Webhook 请求重复（nonce 已使用）"),
    AGENT_TRIGGER_WEBHOOK_RATE_LIMITED(429, 20085, "Webhook 请求过于频繁，请稍后重试"),
    AGENT_TRIGGER_WEBHOOK_TOO_LARGE(413, 20086, "Webhook 请求体过大"),
    AGENT_TRIGGER_WEBHOOK_DISABLED(409, 20087, "Webhook 触发器已停用"),
    CHANNEL_NOT_FOUND(404, 20088, "通道不存在或回调地址已失效"),
    CHANNEL_TYPE_INVALID(400, 20089, "不支持的通道类型"),
    CHANNEL_CALLBACK_REJECTED(401, 20090, "通道回调校验失败"),
    CHANNEL_SECRETS_INVALID(400, 20091, "通道平台凭据不完整或格式不对"),
    CHANNEL_DISABLED(409, 20092, "通道已停用"),
    CHANNEL_RATE_LIMITED(429, 20093, "消息过于频繁，请稍后再试"),
    CHANNEL_BIND_CODE_INVALID(400, 20094, "绑定码无效或已过期"),
    CHANNEL_BIND_CODE_LOCKED(429, 20095, "绑定尝试次数过多，请稍后再试"),

    // -- Tool 20050-20099 --
    TOOL_NOT_FOUND(404, 20050, "工具不存在"),
    TOOL_NOT_ACTIVE(400, 20051, "工具未启用"),
    TOOL_PARAM_INVALID(400, 20052, "工具参数无效"),

    // -- Prompt 20100-20149 --
    PROMPT_NOT_FOUND(404, 20100, "Prompt 不存在"),
    PROMPT_NAME_CONFLICT(409, 20101, "Prompt 名称冲突"),
    PROMPT_VERSION_LOCKED(409, 20102, "已发布的 Prompt 版本不可修改"),

    // -- Trace 20150-20179 --
    TRACE_NOT_FOUND(404, 20150, "Trace 不存在"),

    // ==================== 会话 21000-21999 ====================
    CONVERSATION_NOT_FOUND(404, 21001, "会话不存在"),
    CONVERSATION_AGENT_MISMATCH(400, 21002, "会话与 Agent 不匹配"),

    // ==================== LLM Provider 22000-22999 ====================
    LLM_PROVIDER_NOT_FOUND(404, 22001, "LLM Provider 不存在"),
    LLM_PROVIDER_ALREADY_EXISTS(409, 22002, "LLM Provider 已存在"),
    LLM_PROVIDER_TEST_FAILED(500, 22003, "LLM Provider 连通性测试失败"),
    LLM_PROVIDER_API_KEY_MISSING(400, 22004, "该 Provider 未配置 API Key"),
    MODEL_NOT_FOUND(404, 22005, "模型不存在"),

    // ==================== 文件 30000-30999 ====================
    FILE_READ_FAILED(400, 30001, "读取文件失败"),
    FILE_NOT_FOUND(404, 30002, "文件不存在或已删除"),
    FILE_UPLOAD_FAILED(500, 30003, "文件上传失败"),
    FILE_DELETE_FAILED(500, 30004, "文件删除失败"),
    FILE_DOWNLOAD_FAILED(500, 30005, "文件下载失败"),
    FILE_STORAGE_INIT_FAILED(500, 30006, "存储初始化失败"),

    // ==================== RAG/知识库 31000-31999 ====================
    RAG_STORE_ERROR(500, 31001, "向量存储操作失败"),
    RAG_EMBEDDING_FAILED(500, 31002, "文本向量化失败"),
    RAG_RETRIEVE_FAILED(500, 31003, "知识检索失败"),
    RAG_NOT_ENABLED(503, 31004, "知识库功能未启用"),
    OCR_FAILED(500, 31100, "OCR 识别失败"),

    // ==================== 工作流 32000-32999 ====================
    WORKFLOW_EXECUTE_FAILED(500, 32001, "工作流执行失败"),
    WORKFLOW_PARSE_FAILED(400, 32002, "工作流定义解析失败"),
    WORKFLOW_TEMPLATE_NOT_FOUND(404, 32003, "工作流模板不存在"),

    // ==================== 搜索 33000-33999 ====================
    SEARCH_FAILED(500, 33001, "网络搜索失败"),

    // ==================== MCP 34000-34999 ====================
    MCP_TOOL_CALL_FAILED(500, 34001, "MCP 工具调用失败"),
    MCP_CONFIG_ERROR(400, 34002, "MCP 配置错误"),

    // ==================== 加解密 35000-35999 ====================
    CRYPTO_FAILED(500, 35001, "加解密操作失败"),

    ;

    /**
     * HTTP 状态码（对应 R.code，用于前端判断成功/失败）
     */
    private final int httpStatus;

    /**
     * 业务错误码（对应 R.errCode，用于前端精确区分业务场景）
     */
    private final int code;

    /**
     * 默认消息
     */
    private final String message;

    ErrorCode(int httpStatus, int code, String message) {
        this.httpStatus = httpStatus;
        this.code = code;
        this.message = message;
    }
}
