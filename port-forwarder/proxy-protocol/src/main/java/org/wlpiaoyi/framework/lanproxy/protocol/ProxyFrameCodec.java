package org.wlpiaoyi.framework.lanproxy.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 应用帧编解码。编码输出包含 4 字节长度头；解码入口要求调用方已经收齐完整 body。
 * 长度按无符号大端解释，避免把高位当成负数。
 */
public final class ProxyFrameCodec {
    private ProxyFrameCodec() {}

    /**
     * 把消息编码为完整帧，含长度头。
     *
     * @param message 已通过构造校验的消息
     * @return 可直接写入 TLS 流的字节
     */
    public static byte[] encode(ProxyMessage message) {
        byte[] uriBytes = message.uri().getBytes(StandardCharsets.UTF_8);
        byte[] payload = message.payload();
        int bodyLength = ProxyProtocol.MIN_BODY_LENGTH + uriBytes.length + payload.length;
        ByteBuffer buffer = ByteBuffer.allocate(ProxyProtocol.LENGTH_FIELD_SIZE + bodyLength);
        // length 只统计后面的 body，不含这 4 字节自身。
        buffer.putInt(bodyLength);
        buffer.put(message.type().code());
        buffer.putLong(message.serial());
        buffer.putShort((short) uriBytes.length);
        buffer.put(uriBytes);
        buffer.put(payload);
        return buffer.array();
    }

    /**
     * 解析已经收齐的 body，不含长度头。
     *
     * @throws ProxyProtocolException body 缺失、过短、过长、类型未知或 URI 越界
     */
    public static ProxyMessage decodeBody(byte[] body) {
        if (body == null) throw new ProxyProtocolException("Frame body is missing");
        return decodeBody(body, 0, body.length);
    }

    /**
     * 解析 body 的指定范围。{@code length} 是本帧有效长度，不是数组容量。
     */
    static ProxyMessage decodeBody(byte[] body, int offset, int length) {
        if (length < ProxyProtocol.MIN_BODY_LENGTH) {
            throw new ProxyProtocolException("Frame body shorter than " + ProxyProtocol.MIN_BODY_LENGTH);
        }
        if (length > ProxyProtocol.MAX_BODY_LENGTH) {
            throw new ProxyProtocolException("Frame body exceeds " + ProxyProtocol.MAX_BODY_LENGTH + " bytes");
        }
        ByteBuffer buffer = ByteBuffer.wrap(body, offset, length);
        var type = ProxyMessageType.fromCode(buffer.get());
        long serial = buffer.getLong();
        int uriLength = Short.toUnsignedInt(buffer.getShort());
        int remaining = buffer.remaining();
        // URI 长度必须落在本帧剩余字节内，不能借用下一帧的数据。
        if (uriLength > remaining) {
            throw new ProxyProtocolException("URI length exceeds remaining frame bytes");
        }
        byte[] uriBytes = new byte[uriLength];
        buffer.get(uriBytes);
        byte[] payload = new byte[buffer.remaining()];
        buffer.get(payload);
        return new ProxyMessage(type, serial, new String(uriBytes, StandardCharsets.UTF_8), payload);
    }

    /**
     * 从已收齐的 4 字节长度头读取 body 长度，并校验上下限。
     *
     * @param header 至少 4 字节的长度头
     * @return body 字节数
     * @throws ProxyProtocolException 长度小于最小 body 或超过 1 MiB
     */
    public static int readBodyLength(byte[] header) {
        long length = Integer.toUnsignedLong(ByteBuffer.wrap(header, 0, ProxyProtocol.LENGTH_FIELD_SIZE).getInt());
        if (length < ProxyProtocol.MIN_BODY_LENGTH) {
            throw new ProxyProtocolException("Illegal frame length: " + length);
        }
        if (length > ProxyProtocol.MAX_BODY_LENGTH) {
            throw new ProxyProtocolException("Frame body exceeds " + ProxyProtocol.MAX_BODY_LENGTH + " bytes");
        }
        return (int) length;
    }
}
