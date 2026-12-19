package org.wlpiaoyi.framework.forwarding.utils.socket.model;

import lombok.Getter;
import lombok.Setter;
import org.wlpiaoyi.framework.utils.ValueUtils;

import java.io.Serial;
import java.io.Serializable;

/**
 * 响应消息实体（response → request）。
 * <p>
 * 在 {@link Message} 固定头（10 字节）基础上仅扩展 data 字段，结构更简洁：
 * <pre>
 * | 字段    | 长度 | 说明                  |
 * |---------|------|-----------------------|
 * | dataLen | 2 B  | 载荷字节数（无符号大端） |
 * | data    | N B  | 帧载荷                |
 * </pre>
 * 回传不携带目标地址：request 侧的回读任务在创建时已关联本地连接的 writer，
 * 不靠帧内的消息序号查找连接。tls-v2 和 legacy-v1 共用布局，载荷由调用方按协议处理。
 */
public class ResponseMessage extends Message implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 载荷字节；编码时需要非 null，解析到零长度载荷时返回 null。 */
    @Getter
    @Setter
    private byte[] data;

    public ResponseMessage(int id) {
        super((byte) 1);
        super.id = id;
        super.generateKey();
    }

    /**
     * 将当前消息对象序列化为字节数组。
     * <p>
     * 完整格式：{@code [Message头(10B)] + [dataLen(2B) + data]}。
     * 与无载荷的请求帧不同，响应帧始终含 {@code dataLen}。
     * </p>
     *
     * @param bytes  目标字节数组（需保证长度足够）
     * @param offset 起始写入偏移量（若为负数则视为 0）
     * @return 实际写入的字节数（即消息总长度）
     */
    public int toBytes(byte[] bytes, int offset) {
        if (offset < 0) offset = 0;
        int start = offset;

        int bodyLen = data.length;
        if (bodyLen > 65535) {
            throw new IllegalArgumentException("Data length exceeds 65535 bytes");
        }
        int totalLen = bodyLen + 2;
        offset += super.toBytes(bytes, offset, totalLen);
        ValueUtils.longToBytes(bodyLen, bytes, offset, 2);
        offset += 2;
        System.arraycopy(this.data, 0, bytes, offset, bodyLen);
        offset += bodyLen;
        return offset - start;  // 返回总写入字节数
    }

    @Override
    public int formatBytes(byte[] bytes, int offset, int frameLength) {
        int headerLength = super.formatBytes(bytes, offset, frameLength);
        this.data = readPayload(bytes, offset + headerLength, offset + frameLength);
        return frameLength;
    }
}
