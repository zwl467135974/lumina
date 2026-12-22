package io.lumina.agent.api.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 可绑定通道的精简信息（面向普通用户，不含回调地址与凭据）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChannelOptionVO {

    private Long id;

    private String name;

    private String channelType;

    /** 未绑定是否也可对话 */
    private Integer allowUnbound;

    /** 当前用户是否已绑定该通道 */
    private boolean bound;
}
