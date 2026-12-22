package io.lumina.agent.channel;

/**
 * 平台凭据连通性验证结果
 *
 * <p>只用于管理台展示，{@code detail} 里不得出现凭据明文。
 *
 * @param verified 是否通过
 * @param detail   说明（成功时是平台返回的概况，失败时是平台错误码与原因）
 * @author Lumina Team
 * @since 3.15.0
 */
public record ChannelVerifyResult(boolean verified, String detail) {

    public static ChannelVerifyResult ok(String detail) {
        return new ChannelVerifyResult(true, detail);
    }

    public static ChannelVerifyResult fail(String detail) {
        return new ChannelVerifyResult(false, detail);
    }
}
