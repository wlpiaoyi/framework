package org.wlpiaoyi.framework.tunnel.client;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingPortStats;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTls;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.RequestMessage;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;
import org.wlpiaoyi.framework.utils.socket.IWriter;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Optional;

/**
 * request 侧的入站连接读取处理器。
 * <p>
 * 每个本地应用 TCP 连接创建一个 {@code ServerReader} 实例，并独占一条到 Hub 的出站隧道。
 * 其核心职责：
 * <ul>
 *   <li><b>接收本地应用流量</b>：把本次读取的原始字节封装为 {@link RequestMessage}，不解析业务协议。</li>
 *   <li><b>转发</b>：tls-v2 由 TLS 保护整帧，legacy-v1 使用原有载荷加密。</li>
 *   <li>两端 socket 由 {@link ForwardingTransport.Session} 统一关闭。</li>
 * </ul>
 * </p>
 */
@Slf4j
public class ServerReader implements IReader {

    private final ForwardingTransport.Session session;
    private final InetSocketAddress hub;
    private final Optional<ForwardingTls> tls;
    private final ForwardingWireProtocol wireProtocol;

    /** 本地应用连接的回写通道，由监听器创建此 reader 时传入。 */
    private final IWriter localWriter;

    /** 仅由本会话的入站读任务访问。 */
    private IWriter hubWriter;

    /** 复用的字节缓存，用于将 RequestMessage 序列化后写入 Hub */
    private final byte[] bufferCaches = new byte[ForwardUtils.MAX_CACHE_SIZE];

    /** 消息序号计数器，用于调试追踪 */
    private int messageId = 0;

    /** 当前监听的本地端口号 */
    private final int serverPort;

    public ServerReader(int serverPort, ForwardingTransport.Session session, InetSocketAddress hub,
                        Optional<ForwardingTls> tls, IWriter localWriter) {
        this.serverPort = serverPort;
        this.session = session;
        this.hub = hub;
        this.tls = tls;
        this.localWriter = localWriter;
        this.wireProtocol = tls.map(ForwardingTls::wireProtocol).orElse(ForwardingWireProtocol.LEGACY_V1);
    }

    /**
     * 新连接建立时的回调。
     *
     * @param clientId 监听线程分配的会话追踪 ID（只在当前端口内有意义）
     * @param host     对端地址
     * @param port     对端端口
     * @return 固定返回 1，表示继续读取
     */
    @Override
    public int begin(int clientId, String host, int port) {
        ForwardingPortStats.onConnectionOpen(serverPort);
        log.info("[fw-req] peer-open listenPort={} clientId={} peer={}:{}", serverPort, clientId, host, port);
        return 1;
    }

    /**
     * 收到本地客户端数据时的回调（核心转发逻辑）。
     * <p>
     * 执行流程：
     * <ol>
     *   <li>创建 {@link RequestMessage}，填入目标 host/port（从配置 {@code dict} 中获取）。</li>
     *   <li>按协议设置载荷；传输层给出的零长度回调触发空首帧，通知 Hub 建立目标连接。</li>
     *   <li>获取或创建到 response 模块的连接。</li>
     *   <li>将 message 序列化为字节，通过 Hub writer 发送。</li>
     * </ol>
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param bytes    原始字节数组
     * @param len      本次读取到的有效长度
     * @return 正常返回 0，Hub 建连失败返回 -1 结束会话
     */
    @Override
    public int read(int clientId, byte[] bytes, int len) {
        this.messageId++;
        if (this.messageId < 0) this.messageId = 1;
        // 由本地监听端口决定该会话的目标；目标地址和 Hub 地址不是同一个配置字段。
        RequestMessage message = new RequestMessage(this.messageId);
        {
            String[] addrs = ForwardUtils.getRequestServerAddress(this.serverPort).split(":");
            message.setToken(ForwardingRequestTokens.clientToken());
            message.setHost(addrs[0]);
            message.setPort(Integer.parseInt(addrs[1]));
        }

        if (len > 0) {
            ForwardingPortStats.addBytesUp(serverPort, len);
            // bytes 是传输层复用的读缓冲区，只取本次读取到的字节。
            message.setData(wireProtocol == ForwardingWireProtocol.TLS_V2
                    ? Arrays.copyOf(bytes, len)
                    : SecurityUtils.getSecurity().encrypt(bytes, 0, len));
        }

        String respHost = hub.getHostString();
        int respPort = hub.getPort();

        if (hubWriter == null) {
            // 同一次建连注册独立的回读任务，接收 Hub 回帧并写回原来的本地客户端。
            try {
                var reader = new ClientReader(localWriter, serverPort, wireProtocol);
                hubWriter = tls.isPresent()
                        ? session.connectTls(respHost, respPort, reader, tls.get())
                        : session.connect(respHost, respPort, reader);
                log.info("[fw-req] hub-channel-open clientId={} hub={}:{}", clientId, respHost, respPort);
            } catch (IOException e) {
                ForwardingPortStats.onConnectionError(serverPort);
                log.error("[fw-req] hub-connect-fail clientId={} hub={}:{}", clientId, respHost, respPort, e);
                return -1;
            }
        }

        // 序列化并发送
        int bLen = message.toBytes(this.bufferCaches, 0);
        hubWriter.write(clientId, this.bufferCaches, bLen);

        if (log.isDebugEnabled()) {
            log.debug("[fw-req] client->hub listenPort={} clientId={} msgId={} protocol={} dataLen={} frameLen={} initial={}",
                    serverPort, clientId, message.getId(), wireProtocol, len, bLen, len == 0);
        }
        return 0;
    }

    /**
     * 连接发生异常时的回调。
     * <p>
     * 区分“正常关闭”与“异常错误”打印不同级别日志，会话由传输层关闭。
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param e        异常对象
     */
    @Override
    public void error(int clientId, Exception e) {
        if (SocketQuietErrors.isBenignClose(e)) {
            log.debug("[fw-req] peer-tcp-end listenPort={} clientId={} ({})", serverPort, clientId, e.toString());
        } else {
            ForwardingPortStats.onConnectionError(serverPort);
            log.error("[fw-req] peer-error listenPort={} clientId={}", serverPort, clientId, e);
        }
    }

    /**
     * 连接正常关闭时的回调。
     * <p>
     * 活跃连接计数仅在结束回调中减少一次。
     * </p>
     *
     * @param clientId 连接唯一标识
     */
    @Override
    public void end(int clientId) {
        ForwardingPortStats.onConnectionClose(serverPort);
        log.info("[fw-req] peer-close listenPort={} clientId={}", serverPort, clientId);
    }
}
