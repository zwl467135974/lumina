package io.lumina.agent.api.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 平台凭据连通性验证结果
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChannelVerifyVO {

    private boolean verified;

    private String detail;
}
