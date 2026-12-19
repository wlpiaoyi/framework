package org.wlpiaoyi.framework.forwarding.utils.socket.model;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import org.wlpiaoyi.framework.utils.ValueUtils;

import java.io.Serial;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Random;

/**
 * 转发框架自定义二进制消息协议的基类。
 * <p>
 * 消息头固定格式（共 10 字节）：
 * <pre>
 * | 字段 | 长度 | 说明                |
 * |------|------|---------------------|
 * | len  | 4 B  | 消息总长度（大端序）|
 * | id   | 4 B  | 读任务内的消息序号  |
 * | key  | 1 B  | 兼容用格式校验值    |
 * | type | 1 B  | 消息类型            |
 * </pre>
 * 子类 {@link RequestMessage}（type=2）和 {@link ResponseMessage}（type=1）在此基础上扩展消息体。
 */
@EqualsAndHashCode
class Message implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private static final Random random = new Random();

    /** 用于生成 key 的种子数组 */
    private static final byte[] SEEDS = new byte[]{0x22, 0x55, 0x33, 0x66};

    /** 完整帧总长度（含固定头），编码时计算，解码时从已验证的帧范围获得。 */
    @Getter
    protected int len;

    /** 用于追踪单条链路上的消息，不用于全局标识或回包路由。 */
    @Getter
    protected int id;

    /** 校验键，由 id 和种子生成，用于简单验证消息有效性 */
    @Getter
    private byte key;

    /** 消息类型（业务自定义：1=ResponseMessage, 2=RequestMessage） */
    @Getter
    private final byte type;

    public Message(byte type) {
        this.type = type;
        this.generateKey();
    }

    /**
     * 检查兼容字段是否符合旧版格式。该检查不认证对端或报文完整性，
     * 调用者不能用它替代传输层认证。
     *
     * @return key 不匹配任何种子时返回 true
     */
    public boolean checkKey() {
        for (byte seed : SEEDS) {
            if (this.key == this.id % seed) {
                return false;
            }
        }
        return true;
    }

    /**
     * 根据 id 随机选择一个种子生成 key。
     */
    protected void generateKey() {
        this.key = (byte) (this.id % SEEDS[random.nextInt(SEEDS.length)]);
    }

    /**
     * 将 len 字段写入字节数组（4 字节，大端序）。
     *
     * @param bytes  目标字节数组
     * @param offset 起始偏移量
     * @return 写入的字节数（始终为 4）
     */
    private int writeLen(byte[] bytes, int offset) {
        ValueUtils.longToBytes(this.len, bytes, offset, 4);
        return 4;
    }

    /** 按无符号大端数值读取长度，在范围校验前保留为 long，避免提前转换截断。 */
    static long readFrameLength(byte[] bytes, int offset) {
        return ((long) (bytes[offset] & 0xFF) << 24)
                | ((long) (bytes[offset + 1] & 0xFF) << 16)
                | ((long) (bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    /**
     * 将 id 字段写入字节数组（4 字节，大端序）。
     *
     * @param bytes  目标字节数组
     * @param offset 起始偏移量
     * @return 写入的字节数（始终为 4）
     */
    private int writeId(byte[] bytes, int offset) {
        ValueUtils.longToBytes(this.id, bytes, offset, 4);
        return 4;
    }

    /**
     * 从字节数组读取 id 字段（4 字节，大端序）。
     *
     * @param bytes  源字节数组
     * @param offset 起始偏移量
     * @return 读取的字节数（始终为 4）
     */
    private int readId(byte[] bytes, int offset) {
        this.id = (int) ValueUtils.byteToLong(bytes, offset, 4);
        return 4;
    }

    /**
     * 计算完整帧总长度并写入固定头，调用该方法的子类随后写入消息体。
     * 调用方负责提供足够大的缓冲区；不足时会抛出 {@link ArrayIndexOutOfBoundsException}。
     *
     * @param bytes   目标字节数组（需保证长度足够）
     * @param offset  起始写入偏移量（若为负数则视为 0）
     * @param bodyLen 消息体长度（不含固定头）
     * @return 固定头的写入长度，不包括子类随后写入的消息体
     */
    public int toBytes(byte[] bytes, int offset, int bodyLen) {
        if (offset < 0) offset = 0;
        int start = offset;
        // 计算消息总长度并设置 len
        int totalLen = 4   // len 自身
                + 4        // id
                + 1        // key
                + 1        // type
                + bodyLen;
        this.len = (short) totalLen;  // 旧实现以有符号 short 转换；当前传输层 16 KiB 上限低于 Short.MAX_VALUE。

        // 写入各字段
        offset += writeLen(bytes, offset);      // len (4)
        offset += writeId(bytes, offset);       // id (4)
        bytes[offset++] = this.key;             // key (1)
        bytes[offset++] = this.type;            // type (1)
        return offset - start;
    }

    /** 兼容直接传入字节数组的调用方；按长度字段限定第一个帧。 */
    public int formatBytes(byte[] bytes, int offset) {
        offset = Math.max(0, offset);
        requireField(offset, Integer.BYTES, bytes.length, "frame length");
        long length = readFrameLength(bytes, offset);
        if (length < headerLength() || length > bytes.length - offset) {
            throw new IllegalArgumentException("Invalid forwarding frame length: " + length);
        }
        return formatBytes(bytes, offset, (int) length);
    }

    /**
     * 解析一个完整帧的固定头，子类使用同一有效范围解析消息体。
     * {@code frameLength} 是帧本身的长度，不是数组容量或结束下标。
     */
    public int formatBytes(byte[] bytes, int offset, int frameLength) {
        requireField(offset, frameLength, bytes.length, "frame range");
        if (frameLength < headerLength() || readFrameLength(bytes, offset) != frameLength) {
            throw new IllegalArgumentException("Forwarding frame length does not match the supplied range");
        }
        if (bytes[offset + headerLength() - 1] != type) {
            throw new IllegalArgumentException("Unexpected forwarding message type");
        }
        this.len = frameLength;
        offset += Integer.BYTES;
        offset += readId(bytes, offset);
        this.key = bytes[offset];
        return headerLength();
    }

    /** 用减法比较剩余空间，避免将未验证的偏移与长度相加。end 为本帧结束下标（不包含）。 */
    static void requireField(int offset, int length, int end, String field) {
        if (offset < 0 || offset > end || length < 0 || length > end - offset) {
            throw new IllegalArgumentException("Forwarding " + field + " exceeds the frame boundary");
        }
    }

    static int readUnsignedShort(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
    }

    /** 载荷必须恰好占用帧尾剩余字节；复制有效范围，以便调用者可以复用接收缓冲区。 */
    static byte[] readPayload(byte[] bytes, int offset, int end) {
        requireField(offset, Short.BYTES, end, "payload length");
        int length = readUnsignedShort(bytes, offset);
        offset += Short.BYTES;
        if (length != end - offset) {
            throw new IllegalArgumentException("Forwarding payload length does not match the frame boundary");
        }
        return length == 0 ? null : Arrays.copyOfRange(bytes, offset, end);
    }

    public static int headerLength(){
        return 10;
    }
}
