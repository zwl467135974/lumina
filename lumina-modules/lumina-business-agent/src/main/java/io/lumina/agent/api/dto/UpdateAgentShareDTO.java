package io.lumina.agent.api.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 更新 Agent 分享 DTO（字段为 null 表示不修改）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class UpdateAgentShareDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Size(max = 100, message = "分享名称不能超过 100 个字符")
    private String name;

    @Size(max = 500, message = "欢迎语不能超过 500 个字符")
    private String welcomeMessage;

    private Boolean enabled;

    /** 过期时间（必须晚于当前时间；传 null 表示不修改，如需清空过期时间使用 clearExpiresAt=true） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime expiresAt;

    /** 是否清空过期时间（改为永不过期） */
    private Boolean clearExpiresAt;
}
