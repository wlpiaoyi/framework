package org.wlpiaoyi.framework.lanproxy.protocol;

/**
 * 应用帧类型。控制连接使用认证、建连、断开和心跳；数据连接在配对后主要传输 {@link #TRANSFER}。
 * 未列出的类型视为协议错误，解码时直接拒绝。
 */
public enum ProxyMessageType {
    /** 客户端 → 服务器。{@code uri=clientId}，载荷为 token 明文。 */
    AUTH((byte) 0x01),
    /** 服务器 → 客户端。认证通过。 */
    AUTH_OK((byte) 0x02),
    /**
     * 双向。控制连接上服务器通知客户端连接内网，载荷为 {@link ConnectTarget}；
     * 数据连接上客户端回报配对，{@code uri=sessionId@clientId}，载荷为同一 token。
     */
    CONNECT((byte) 0x03),
    /** 双向。结束一条用户会话。 */
    DISCONNECT((byte) 0x04),
    /** 双向。用户会话字节，{@code uri=sessionId}。 */
    TRANSFER((byte) 0x05),
    /** 双向。空闲保活。 */
    HEARTBEAT((byte) 0x07);

    private final byte code;

    ProxyMessageType(byte code) {
        this.code = code;
    }

    public byte code() {
        return code;
    }

    /**
     * 把帧内类型字节还原为枚举。
     *
     * @param code 帧中的类型字节
     * @return 对应类型
     * @throws ProxyProtocolException 遇到未知类型时抛出，调用方应关闭当前连接
     */
    public static ProxyMessageType fromCode(byte code) {
        for (var type : values()) {
            if (type.code == code) return type;
        }
        throw new ProxyProtocolException("Unknown proxy message type: " + (code & 0xFF));
    }
}
