package org.wlpiaoyi.framework.forwarding.utils.socket.model;

import lombok.Getter;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.util.Objects;

/**
 * 为一条读取链路组装一帧。TCP 和 TLS 的单次读取都不保证与应用帧边界对齐：
 * 一帧可能跨多次读取，一次读取也可能包含多个帧。
 * <p>
 * 缓冲区先收齐并校验 4 字节的总长度，再按声明范围收齐剩余内容。
 * 帧完成后只有 {@link #getFrameLength()} 范围内的字节有效。调用方解析完一帧后
 * 必须调用 {@link #reset()}，再继续消费同一次读取中剩余的字节。
 */
public class BufferCaches {

    @Getter
    private final byte[] buffers = new byte[ForwardUtils.MAX_CACHE_SIZE];

    private int buffered;
    /** 0 表示长度字段尚未收齐。 */
    private int declaredLength;

    /**
     * 只消费输入数组的 {@code [off, len)} 中属于当前帧的字节，未完成的数据保留至下一次调用。
     *
     * @param bytes 本次读取使用的输入数组
     * @param off 起始下标（包含）
     * @param len 结束下标（不包含），不是从 {@code off} 起算的字节数
     * @return 未完成返回 -1；完成且输入用完返回 0；完成且仍有输入则返回下一帧起始下标
     * @throws IllegalArgumentException 帧长度小于公共头或超过帧缓冲区容量时抛出
     */
    public synchronized int loadIfNeed(byte[] bytes, int off, int len) {
        Objects.checkFromToIndex(off, len, bytes.length);
        if (off == len) return -1;
        if (declaredLength != 0 && buffered == declaredLength) {
            throw new IllegalStateException("Reset the completed frame before reading another");
        }

        if (declaredLength == 0) {
            off = copy(bytes, off, len, Integer.BYTES);
            if (buffered < Integer.BYTES) return -1;

            long length = Message.readFrameLength(buffers, 0);
            if (length < Message.headerLength() || length > buffers.length) {
                throw new IllegalArgumentException("Invalid forwarding frame length: " + length);
            }
            declaredLength = (int) length;
        }

        off = copy(bytes, off, len, declaredLength);
        return buffered == declaredLength ? (off == len ? 0 : off) : -1;
    }

    private int copy(byte[] bytes, int off, int end, int targetLength) {
        int count = Math.min(end - off, targetLength - buffered);
        System.arraycopy(bytes, off, buffers, buffered, count);
        buffered += count;
        return off + count;
    }

    /** 完整帧的有效长度；尚无完整帧时返回 0。 */
    public synchronized int getFrameLength() {
        return buffered == declaredLength ? declaredLength : 0;
    }

    /** 仅清除组帧状态，不清零数组；后续解析不能把数组容量当作有效长度。 */
    public synchronized void reset() {
        buffered = 0;
        declaredLength = 0;
    }
}
