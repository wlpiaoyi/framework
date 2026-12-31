package org.wlpiaoyi.framework.forwarding.utils.socket.model;

import lombok.Getter;
import lombok.Setter;
import org.wlpiaoyi.framework.utils.ValueUtils;

import java.io.Serial;
import java.nio.charset.StandardCharsets;

/**
 * 请求消息实体（request → response）。
 * <p>
 * 在 {@link Message} 固定头（10 字节）基础上扩展以下字段：
 * <pre>
 * | 字段    | 长度 | 说明                  |
 * |---------|------|-----------------------|
 * | token   | 8 B  | 客户端令牌（long，大端序） |
 * | hostLen | 2 B  | 目标主机的 UTF-8 字节数 |
 * | host    | N B  | 目标主机（UTF-8）     |
 * | port    | 4 B  | 目标端口（大端序）    |
 * | dataLen | 2 B  | 可选的载荷字节数      |
 * | data    | N B  | 可选的帧载荷          |
 * </pre>
 * 两个长度字段都是无符号大端数值。消息类不决定载荷编码；
 * tls-v2 由外层 TLS 保护整帧，legacy-v1 的调用方负责旧版载荷处理。
 */
public class RequestMessage extends Message implements java.io.Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 客户端令牌，固定按 8 字节大端写入请求帧。 */
    @Getter
    @Setter
    private long token;

    /** 目标主机名或 IP */
    @Getter
    @Setter
    private String host;

    /** 目标端口号 */
    @Getter
    @Setter
    private int port;

    /** 帧载荷；无业务数据时可以省略。 */
    @Getter
    @Setter
    private byte[] data;

    public RequestMessage(int id) {
        super((byte) 2);
        super.id = id;
        super.generateKey();
    }

    /**
     * 将 port 字段写入字节数组（4 字节，大端序）。
     *
     * @param bytes  目标字节数组
     * @param offset 起始偏移量
     * @return 写入的字节数（始终为 4）
     */
    private int writePort(byte[] bytes, int offset) {
        ValueUtils.longToBytes(this.port, bytes, offset, 4);
        return 4;
    }

    /**
     * 从字节数组读取 port 字段（4 字节，大端序）。
     *
     * @param bytes  源字节数组
     * @param offset 起始偏移量
     * @return 读取的字节数（始终为 4）
     */
    private int readPort(byte[] bytes, int offset) {
        this.port = (int) ValueUtils.byteToLong(bytes, offset, 4);
        return 4;
    }

    /** 按大端写入完整 8 字节，允许负数 long。 */
    private void writeToken(byte[] bytes, int offset) {
        long value = this.token;
        for (int i = Long.BYTES - 1; i >= 0; i--) {
            bytes[offset + i] = (byte) value;
            value >>= 8;
        }
    }

    /** 按大端读回完整 8 字节，保留符号位。 */
    private static long readToken(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 0; i < Long.BYTES; i++) {
            value = (value << 8) | (bytes[offset + i] & 0xFFL);
        }
        return value;
    }

    /**
     * 将当前消息对象序列化为字节数组。
     * <p>
     * 完整格式：{@code [Message头(10B)] + [token(8B)] + [hostLen(2B) + host] + [port(4B)] + [dataLen(2B) + data]}
     * 无数据的应用首帧省略最后的 {@code dataLen} 和 {@code data}，但保留令牌和目标地址用于建连。
     * 这与 TLS 握手无关。
     * </p>
     *
     * @param bytes  目标字节数组（需保证长度足够）
     * @param offset 起始写入偏移量（若为负数则视为 0）
     * @return 实际写入的字节数（即消息总长度）
     */
    public int toBytes(byte[] bytes, int offset) {
        if (offset < 0) offset = 0;
        int start = offset;
        // 预先获取 host 字节以计算总长度
        byte[] hostBytes = this.host.getBytes(StandardCharsets.UTF_8);
        int hostLen = hostBytes.length;
        if (hostLen > 65535) {
            throw new IllegalArgumentException("Host length exceeds 65535 bytes");
        }
        int bodyLen = 0;
        if (this.data != null) bodyLen = data.length;
        if (bodyLen > 65535) {
            throw new IllegalArgumentException("Data length exceeds 65535 bytes");
        }

        // 计算消息体长度（不含 Message 固定头）
        int totalLen = Long.BYTES  // token
                + 2 + hostLen      // host 长度 + host 数据
                + 4;               // port
        if (bodyLen > 0) totalLen += (2 + bodyLen);
        offset += super.toBytes(bytes, offset, totalLen);

        writeToken(bytes, offset);
        offset += Long.BYTES;

        // 写入 host 长度和内容
        ValueUtils.longToBytes(hostLen, bytes, offset, 2);
        offset += 2;
        System.arraycopy(hostBytes, 0, bytes, offset, hostLen);
        offset += hostLen;

        offset += writePort(bytes, offset);     // port (4)

        if (bodyLen > 0) {
            // 写入 data 长度和内容
            ValueUtils.longToBytes(bodyLen, bytes, offset, 2);
            offset += 2;
            System.arraycopy(this.data, 0, bytes, offset, bodyLen);
            offset += bodyLen;
        }
        return offset - start;  // 返回总写入字节数
    }

    @Override
    public int formatBytes(byte[] bytes, int off, int frameLength) {
        int headerLength = super.formatBytes(bytes, off, frameLength);
        int end = off + frameLength;
        off += headerLength;
        requireField(off, Long.BYTES, end, "token");
        this.token = readToken(bytes, off);
        off += Long.BYTES;
        requireField(off, Short.BYTES, end, "host length");
        int hostLen = readUnsignedShort(bytes, off);
        off += Short.BYTES;
        requireField(off, hostLen + Integer.BYTES, end, "host and port");
        this.host = new String(bytes, off, hostLen, StandardCharsets.UTF_8);
        off += hostLen;
        off += readPort(bytes, off);

        // 端口字段后没有剩余字节是合法的无载荷帧；如有剩余字节则检查载荷长度。
        this.data = off == end ? null : readPayload(bytes, off, end);
        return frameLength;
    }
}
