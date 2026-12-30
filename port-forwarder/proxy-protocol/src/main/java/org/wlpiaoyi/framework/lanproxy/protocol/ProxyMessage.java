package org.wlpiaoyi.framework.lanproxy.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * 一条已解码或待编码的应用帧。
 * <p>
 * {@code uri} 承载 {@code clientId}、{@code sessionId} 等短文本；{@code payload} 按消息类型解释。
 * 构造时会复制载荷，并拒绝超长 URI 或超过 1 MiB 的 body。{@link #payload()} 再次返回副本，
 * 避免调用方改到内部数组。
 * </p>
 */
public final class ProxyMessage {
    private final ProxyMessageType type;
    private final long serial;
    private final String uri;
    private final byte[] payload;

    /**
     * @param type    消息类型，不能为空
     * @param serial  发送方序号，用于排查，不作为会话路由键
     * @param uri     短文本，{@code null} 视为空串
     * @param payload 载荷，{@code null} 视为空数组
     * @throws ProxyProtocolException URI 或整帧超过上限
     */
    public ProxyMessage(ProxyMessageType type, long serial, String uri, byte[] payload) {
        this.type = Objects.requireNonNull(type, "type");
        this.serial = serial;
        this.uri = uri == null ? "" : uri;
        this.payload = payload == null ? new byte[0] : payload.clone();
        int uriBytes = this.uri.getBytes(StandardCharsets.UTF_8).length;
        if (uriBytes > ProxyProtocol.MAX_URI_LENGTH) {
            throw new ProxyProtocolException("URI exceeds " + ProxyProtocol.MAX_URI_LENGTH + " bytes");
        }
        int bodyLength = ProxyProtocol.MIN_BODY_LENGTH + uriBytes + this.payload.length;
        if (bodyLength > ProxyProtocol.MAX_BODY_LENGTH) {
            throw new ProxyProtocolException("Frame body exceeds " + ProxyProtocol.MAX_BODY_LENGTH + " bytes");
        }
    }

    public ProxyMessageType type() {
        return type;
    }

    public long serial() {
        return serial;
    }

    public String uri() {
        return uri;
    }

    /** @return 载荷副本，调用方修改返回值不会影响本对象 */
    public byte[] payload() {
        return payload.clone();
    }

    /** 构造一条空载荷心跳。 */
    public static ProxyMessage heartbeat(long serial) {
        return new ProxyMessage(ProxyMessageType.HEARTBEAT, serial, "", new byte[0]);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof ProxyMessage other)) return false;
        return serial == other.serial
                && type == other.type
                && uri.equals(other.uri)
                && Arrays.equals(payload, other.payload);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, serial, uri, Arrays.hashCode(payload));
    }
}
