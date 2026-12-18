package org.wlpiaoyi.framework.forwarding.response;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingLog;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.BufferCaches;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.RequestMessage;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;
import org.wlpiaoyi.framework.utils.socket.IWriter;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * response 侧用于读取 request 模块（Hub）数据的处理器。
 * <p>
 * 每个来自 request 的新连接都会创建一个 {@code ServerReader} 实例。
 * 核心职责：
 * <ul>
 *   <li><b>粘包处理</b>：使用 {@link BufferCaches} 组装完整帧。</li>
 *   <li><b>解析请求</b>：将字节流反序列化为 {@link RequestMessage}，提取目标 host/port 与加密数据。</li>
 *   <li><b>解密转发</b>：使用 {@link SecurityUtils#getSecurity()} 解密，并发送给目标。</li>
 *   <li>按目标地址缓存连接，socket 由 {@link ForwardingTransport.Session} 统一关闭。</li>
 * </ul>
 * </p>
 */
@Slf4j
public class ServerReader implements IReader {

    private final ForwardingTransport.Session session;

    /** 仅由本会话的入站读任务访问。 */
    private final Map<String, IWriter> targetWriters = new HashMap<>();

    /** 消息序号计数器 */
    private int messageId = 0;

    /** 粘包/拆包缓冲区 */
    private final BufferCaches bufferCaches = new BufferCaches();

    public ServerReader(ForwardingTransport.Session session) {
        this.session = session;
    }

    /**
     * Hub 新连接建立时的回调。
     *
     * @param clientId 连接唯一标识
     * @param host     对端地址
     * @param port     对端端口
     * @return 固定返回 1
     */
    @Override
    public int begin(int clientId, String host, int port) {
        log.info("[fw-res] peer-open clientId={} peer={}:{}", clientId, host, port);
        return 1;
    }

    /**
     * 收到 Hub 数据时的回调。
     * <p>
     * 循环调用私有 {@link #read} 处理所有完整帧，解决 TCP 粘包问题。
     * </p>
     *
     * @param writer   用于回写数据的 writer（传递给 ClientReader）
     * @param clientId 连接唯一标识
     * @param readBytes 读取到的字节数组
     * @param readLen   本次读取有效长度
     * @return 正常返回 0，目标建连失败返回 -1 结束会话
     */
    @Override
    public int read(IWriter writer, int clientId, byte[] readBytes, int readLen) {
        if (readLen == 0) return 0;
        if (log.isDebugEnabled()) {
            log.debug("[fw-res] peer-read clientId={} msgLen={} msg={}", clientId, readLen,
                    ForwardingLog.hexPreview(readBytes, 0, readLen, ForwardingLog.DEFAULT_HEX_PREVIEW_BYTES));
        }
        int off = this.read(writer, clientId, readBytes, 0, readLen);
        while (off > 0) {
            off = this.read(writer, clientId, readBytes, off, readLen);
        }
        return off;
    }

    /**
     * Hub 连接发生异常时的回调。
     * <p>
     * 区分正常关闭与异常错误，并级联断开所有目标连接。
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param e        异常对象
     */
    @Override
    public void error(int clientId, Exception e) {
        if (SocketQuietErrors.isBenignClose(e)) {
            log.debug("[fw-res] peer-tcp-end clientId={} ({})", clientId, e.toString());
        } else {
            log.error("[fw-res] peer-error clientId={}", clientId, e);
        }
    }

    /**
     * Hub 连接正常关闭时的回调。
     * <p>
     * 级联断开所有关联的真实目标连接，清理资源。
     * </p>
     *
     * @param clientId 连接唯一标识
     */
    @Override
    public void end(int clientId) {
        log.info("[fw-res] peer-close clientId={}", clientId);
    }

    private IWriter getTargetWriter(int clientId, String host, int port, IWriter serverWriter) {
        String key = host + ":" + port;
        IWriter targetWriter = targetWriters.get(key);
        if (targetWriter != null) return targetWriter;
        try {
            targetWriter = session.connect(host, port, new ClientReader(serverWriter));
            targetWriters.put(key, targetWriter);
            log.info("[fw-res] target-channel-open clientId={} target={}:{}", clientId, host, port);
            return targetWriter;
        } catch (IOException e) {
            log.error("[fw-res] target-connect-fail clientId={} target={}:{}", clientId, host, port, e);
            return null;
        }
    }

    /**
     * 处理单帧 RequestMessage 的核心方法。
     * <p>
     * 执行流程：
     * <ol>
     *   <li>通过 {@link BufferCaches#loadIfNeed} 组装完整帧。</li>
     *   <li>解析 {@link RequestMessage}，校验消息合法性。</li>
     *   <li>解密数据（若有）。</li>
     *   <li>获取或创建到目标服务器的连接，将明文写入。</li>
     * </ol>
     * </p>
     *
     * @param writer   用于回写的 writer
     * @param clientId 连接唯一标识
     * @param bytes    字节数组
     * @param off      本次处理起始偏移
     * @param len      本次读取的有效字节数
     * @return 下一帧起始偏移；若帧不完整返回 0，建连失败返回 -1
     */
    private int read(IWriter writer, int clientId, byte[] bytes, int off, int len) {
        int cOff = -1;
        try {
            this.messageId++;
            if (this.messageId < 0) this.messageId = 1;
            if (log.isDebugEnabled()) {
                log.debug("[fw-res] hub-tcp-assemble clientId={} slice=[{}, {}) readCallLen={}", clientId, off, len, len);
            }
            // 粘包处理
            cOff = this.bufferCaches.loadIfNeed(bytes, off, len);
            if (cOff == -1) {
                if (log.isTraceEnabled()) {
                    log.trace("[fw-res] hub tcp chunk clientId={} frame-incomplete bytesThisCall={}", clientId, len - off);
                }
                return 0;
            }

            // 帧完整，解析 RequestMessage
            int frameLength = this.bufferCaches.getFrameLength();
            RequestMessage message = new RequestMessage(this.messageId);
            message.formatBytes(this.bufferCaches.getBuffers(), 0, frameLength);
            if (message.checkKey()) throw new RuntimeException("message check error！clientId:" + clientId);

            if (log.isDebugEnabled()) {
                int encN = message.getData() == null ? 0 : message.getData().length;
                log.debug("[fw-res] request-parsed clientId={} wireMsgId={} wireDeclaredLen={} target={}:{} encPayloadLen={} wireHeadHex={}",
                        clientId, message.getId(), frameLength, message.getHost(), message.getPort(), encN,
                        ForwardingLog.hexPreview(this.bufferCaches.getBuffers(), 0, frameLength, 16));
            }

            // 获取或创建到真实目标的连接
            IWriter targetWriter = this.getTargetWriter(clientId, message.getHost(), message.getPort(), writer);
            if (targetWriter == null) return -1;

            // 有数据则解密并转发给目标
            if (message.getData() != null && message.getData().length > 0) {
                log.debug("[fw-res] request cipher clientId={} msgId={} target={}:{} encLen={} encHex={}",
                        clientId, message.getId(), message.getHost(), message.getPort(), message.getData().length,
                        ForwardingLog.hexPreview(message.getData()));
                var data = SecurityUtils.getSecurity().decrypt(message.getData(), 0, message.getData().length);
                log.debug("[fw-res] request plain clientId={} msgId={} target={}:{} plainLen={} previewHex={}",
                        clientId, message.getId(), message.getHost(), message.getPort(), data.length,
                        ForwardingLog.hexPreview(data, 0, data.length, ForwardingLog.DEFAULT_HEX_PREVIEW_BYTES));

                targetWriter.write(clientId, data, data.length);
            } else {
                log.debug("[fw-res] request no-payload clientId={} msgId={} target={}:{}",
                        clientId, message.getId(), message.getHost(), message.getPort());
            }
            return cOff;
        } finally {
            // 处理完一帧后重置缓冲区
            if (cOff != -1) this.bufferCaches.reset();
        }
    }
}
