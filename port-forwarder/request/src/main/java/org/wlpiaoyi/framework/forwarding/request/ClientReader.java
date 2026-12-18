package org.wlpiaoyi.framework.forwarding.request;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingPortStats;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.BufferCaches;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.ResponseMessage;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;

/**
 * request 侧用于读取 response 模块（Hub）回传数据的处理器。
 * <p>
 * 每个到 Hub 的出站连接都由单独的读任务调用一个 {@code ClientReader} 实例。
 * 职责：
 * <ul>
 *   <li>处理 TCP 粘包/拆包：使用 {@link BufferCaches} 累积字节，直到凑齐完整一帧。</li>
 *   <li>解析 {@link ResponseMessage}，仅按 legacy-v1 解密载荷。</li>
 *   <li>通过 {@link #serverWriter} 将业务字节回写给本地客户端。</li>
 *   <li>Hub 连接结束时，级联关闭浏览器侧连接，保证生命周期对齐。</li>
 * </ul>
 * </p>
 */
@Slf4j
public class ClientReader implements IReader {

    /** 用于将解密后的数据回写给本地浏览器/客户端 */
    private final IWriter serverWriter;
    private final ForwardingWireProtocol wireProtocol;

    /** 当前监听的本地端口号（用于流量统计） */
    private final int listenPort;

    /** 消息序号计数器 */
    private int messageId = 0;

    /** 粘包/拆包缓冲区，负责从 TCP 流中组装完整的消息帧 */
    private final BufferCaches bufferCaches = new BufferCaches();

    public ClientReader(IWriter serverWriter, int listenPort, ForwardingWireProtocol wireProtocol) {
        this.serverWriter = serverWriter;
        this.listenPort = listenPort;
        this.wireProtocol = wireProtocol;
    }

    /**
     * Hub 连接建立时的回调。
     *
     * @param clientId 连接唯一标识
     * @param host     Hub 对端地址
     * @param port     Hub 对端端口
     * @return 固定返回 1
     */
    @Override
    public int begin(int clientId, String host, int port) {
        log.info("[fw-req] hub-socket-ready clientId={} hubPeer={}:{}", clientId, host, port);
        return 1;
    }

    /**
     * 收到 Hub 数据时的回调。
     * <p>
     * 由于 TCP 是流式协议，单次 read 可能包含多个完整消息，也可能只包含部分消息。
     * 因此使用循环调用私有 {@link #read} 方法，确保一次回调中处理所有完整帧。
     * </p>
     *
     * @param writer   Hub 侧的 writer（当前未使用）
     * @param clientId 连接唯一标识
     * @param readBytes 读取到的字节数组
     * @param readLen   本次读取到的有效长度
     * @return 固定返回 0
     */
    @Override
    public int read(IWriter writer, int clientId, byte[] readBytes, int readLen) {
        int off = this.read(writer, clientId, readBytes, 0, readLen);
        while (off > 0) {
            off = this.read(writer, clientId, readBytes, off, readLen);
        }
        return 0;
    }

    /**
     * Hub 连接发生异常时的回调。
     *
     * @param clientId 连接唯一标识
     * @param e        异常对象
     */
    @Override
    public void error(int clientId, Exception e) {
        if (SocketQuietErrors.isBenignClose(e)) {
            log.debug("[fw-req] hub-read-closed clientId={} ({})", clientId, e.toString());
        } else {
            log.error("[fw-req] hub-read-error clientId={}", clientId, e);
        }
    }

    /**
     * Hub 连接正常结束时的回调。
     * <p>
     * 通常因 response 侧目标服务器关闭连接，此时需要级联关闭浏览器侧的 TCP 连接，
     * 使本地应用能感知到连接结束。
     * </p>
     *
     * @param clientId 连接唯一标识
     */
    @Override
    public void end(int clientId) {
        log.info("[fw-req] hub-read-end clientId={}", clientId);
    }

    /**
     * 处理单帧 ResponseMessage 的核心方法。
     * <p>
     * 执行流程：
     * <ol>
     *   <li>通过 {@link BufferCaches#loadIfNeed} 检查当前字节是否凑齐完整帧。</li>
     *   <li>若帧不完整（{@code cOff == -1}），返回 0，等待下一次 read 回调。</li>
     *   <li>帧完整后，用 {@link ResponseMessage#formatBytes} 解析消息头与载荷。</li>
     *   <li>仅当协议为 legacy-v1 时解密载荷。</li>
     *   <li>将明文通过 {@link #serverWriter} 写回浏览器。</li>
     * </ol>
     * </p>
     *
     * @param writer   Hub 侧 writer
     * @param clientId 连接唯一标识
     * @param bytes    字节数组
     * @param off      本次处理的起始偏移量
     * @param len      本次读取的有效字节数
     * @return 下一帧的起始偏移量；若当前帧不完整返回 0；处理完毕后由外层循环判断是否还有剩余数据
     */
    private int read(IWriter writer, int clientId, byte[] bytes, int off, int len) {
        int cOff = -1;
        try {
            this.messageId++;
            if (this.messageId < 0) this.messageId = 1;
            if (log.isDebugEnabled()) {
                log.debug("[fw-req] hub-tcp-assemble clientId={} slice=[{}, {}) of readCallLen={}", clientId, off, len, len);
            }

            // 粘包处理：尝试组装完整帧
            cOff = this.bufferCaches.loadIfNeed(bytes, off, len);
            if (cOff == -1) {
                if (log.isTraceEnabled()) {
                    log.trace("[fw-req] hub->client frame-incomplete clientId={} bytesThisCall={}", clientId, len - off);
                }
                return 0;
            }

            // 帧已完整，解析 ResponseMessage
            int frameLength = this.bufferCaches.getFrameLength();
            ResponseMessage message = new ResponseMessage(this.messageId);
            message.formatBytes(this.bufferCaches.getBuffers(), 0, frameLength);
            if (message.checkKey()) throw new RuntimeException("message check error！clientId:" + clientId);

            byte[] payload = message.getData();
            if (payload == null || payload.length == 0) {
                log.debug("[fw-req] hub->client empty-payload clientId={} wireMsgId={} wireDeclaredLen={} (no write to browser)",
                        clientId, message.getId(), message.getLen());
                return cOff;
            }

            var data = wireProtocol == ForwardingWireProtocol.TLS_V2
                    ? payload : SecurityUtils.getSecurity().decrypt(payload, 0, payload.length);
            ForwardingPortStats.addBytesDown(listenPort, data.length);
            this.serverWriter.write(clientId, data, data.length);

            log.debug("[fw-req] hub->client delivered clientId={} respMsgId={} protocol={} frameLen={} dataLen={}",
                    clientId, message.getId(), wireProtocol, frameLength, data.length);
            return cOff;
        } finally {
            // 若已处理完一帧，重置缓冲区准备接收下一帧
            if (cOff != -1) this.bufferCaches.reset();
        }
    }
}
