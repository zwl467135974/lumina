package io.lumina.agent.api.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 创建 Agent 分享 DTO
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CreateAgentShareDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 分享名称（为空时默认使用 Agent 名称） */
    @Size(max = 100, message = "分享名称不能超过 100 个字符")
    private String name;

    /** 公开页欢迎语 */
    @Size(max = 500, message = "欢迎语不能超过 500 个字符")
    private String welcomeMessage;

    /** 是否启用（默认 true） */
    private Boolean enabled;

    /** 过期时间（为空表示永不过期；必须晚于当前时间） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime expiresAt;
}
