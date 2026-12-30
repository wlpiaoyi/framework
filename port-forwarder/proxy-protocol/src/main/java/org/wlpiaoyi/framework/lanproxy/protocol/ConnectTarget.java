package org.wlpiaoyi.framework.lanproxy.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 控制连接 {@code CONNECT} 帧里下发的内网目标。
 * <p>
 * 载荷布局为：2 字节大端主机名长度、UTF-8 主机名、2 字节大端端口。
 * 不用 {@code host:port} 文本拆分，避免 IPv6 地址里的冒号被误当成端口分隔符。
 * </p>
 */
public record ConnectTarget(String lanHost, int lanPort) {
    /**
     * 编码为 {@code CONNECT} 载荷。
     *
     * @throws ProxyProtocolException 主机为空、过长，或端口不在 1–65535
     */
    public byte[] encode() {
        if (lanHost == null || lanHost.isBlank()) {
            throw new ProxyProtocolException("lanHost is missing");
        }
        if (lanPort < 1 || lanPort > 65535) {
            throw new ProxyProtocolException("lanPort is out of range");
        }
        byte[] hostBytes = lanHost.getBytes(StandardCharsets.UTF_8);
        if (hostBytes.length > 0xFFFF) {
            throw new ProxyProtocolException("lanHost exceeds 65535 bytes");
        }
        ByteBuffer buffer = ByteBuffer.allocate(2 + hostBytes.length + 2);
        buffer.putShort((short) hostBytes.length);
        buffer.put(hostBytes);
        buffer.putShort((short) lanPort);
        return buffer.array();
    }

    /**
     * 解析 {@code CONNECT} 载荷。
     *
     * @throws ProxyProtocolException 载荷缺失、截断、主机为空或端口非法
     */
    public static ConnectTarget decode(byte[] payload) {
        if (payload == null || payload.length < 4) {
            throw new ProxyProtocolException("CONNECT target payload is truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(payload);
        int hostLength = Short.toUnsignedInt(buffer.getShort());
        if (hostLength < 1 || hostLength > buffer.remaining() - 2) {
            throw new ProxyProtocolException("CONNECT target host length is invalid");
        }
        byte[] hostBytes = new byte[hostLength];
        buffer.get(hostBytes);
        int lanPort = Short.toUnsignedInt(buffer.getShort());
        if (buffer.hasRemaining()) {
            throw new ProxyProtocolException("CONNECT target payload has trailing bytes");
        }
        String lanHost = new String(hostBytes, StandardCharsets.UTF_8);
        if (lanHost.isBlank() || lanPort < 1) {
            throw new ProxyProtocolException("CONNECT target is invalid");
        }
        return new ConnectTarget(lanHost, lanPort);
    }
}
