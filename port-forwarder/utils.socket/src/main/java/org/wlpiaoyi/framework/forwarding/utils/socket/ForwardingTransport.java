package org.wlpiaoyi.framework.forwarding.utils.socket;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.spi.LoggingEventBuilder;
import org.wlpiaoyi.framework.utils.MapUtils;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;

import javax.net.ssl.SSLSocket;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * request 和 response 共享的传输层实现；每个进程各持有一套监听器和连接配额。
 * <p>
 * 每个端口由独立的非守护平台线程执行 {@code accept()}。监听线程只接收和登记连接；
 * 入站握手由入站任务负责；出站握手由发起建连的任务完成，通过后才启动对应的出站读任务。
 * 默认每个读任务使用一个虚拟线程，实际并发量由入站会话和出站 socket 配额限制，
 * 达到上限时立即拒绝，不排队等待许可。TLS 入站在握手完成前只占用握手名额，
 * 通过后再换成转发会话名额，避免未认证连接占满转发池。
 */
@Slf4j
public final class ForwardingTransport implements AutoCloseable {
    public static final int DEFAULT_MAX_SESSIONS = 128;
    public static final int DEFAULT_MAX_PENDING_HANDSHAKES = 32;
    public static final String HANDSHAKE_ACCEPTED = "accepted";
    public static final String HANDSHAKE_FAILED = "handshake-failed";
    public static final String HANDSHAKE_TIMEOUT = "timeout";
    public static final String HANDSHAKE_QUOTA = "handshake-quota";
    public static final String HANDSHAKE_SESSION_QUOTA = "session-quota";
    public static final String HANDSHAKE_CLOSED = "closed";

    private final ExecutorService io;
    private final ScheduledThreadPoolExecutor handshakeDeadlines;
    private final int maxSessions;
    private final int maxPendingHandshakes;
    /** 已通过 TLS 与协议校验、进入转发的会话许可。 */
    private final Semaphore sessionSlots;
    /** TLS 入站在握手完成前占用的许可；普通 TCP 监听不使用。 */
    private final Semaphore handshakeSlots;
    /** 每条正在建连或已建立的出站链路占一个许可。 */
    private final Semaphore outboundSlots;
    private final CopyOnWriteArrayList<HandshakeObserver> handshakeObservers = new CopyOnWriteArrayList<>();
    private final AtomicLong rejectedSessions = new AtomicLong();
    private final AtomicLong rejectedHandshakes = new AtomicLong();
    private final AtomicLong rejectedOutbound = new AtomicLong();
    private final Set<ServerSocket> listeners = new HashSet<>();
    private final Set<Session> sessions = new HashSet<>();
    /** 保护监听器、会话集合及进程级关闭状态。 */
    private final Object lifecycle = new Object();
    private boolean closed;

    public ForwardingTransport(int maxSessions, int maxOutboundSockets) {
        this(maxSessions, maxOutboundSockets, defaultPendingHandshakes(maxSessions),
                Thread.ofVirtual().name("fw-io-", 0).factory());
    }

    public ForwardingTransport(int maxSessions, int maxOutboundSockets, int maxPendingHandshakes) {
        this(maxSessions, maxOutboundSockets, maxPendingHandshakes,
                Thread.ofVirtual().name("fw-io-", 0).factory());
    }

    ForwardingTransport(int maxSessions, int maxOutboundSockets, ThreadFactory threadFactory) {
        this(maxSessions, maxOutboundSockets, defaultPendingHandshakes(maxSessions), threadFactory);
    }

    ForwardingTransport(int maxSessions, int maxOutboundSockets, int maxPendingHandshakes, ThreadFactory threadFactory) {
        if (maxSessions < 1 || maxOutboundSockets < 1 || maxPendingHandshakes < 1) {
            throw new IllegalArgumentException("Connection limits must be positive");
        }
        if (maxPendingHandshakes > maxSessions) {
            throw new IllegalArgumentException("maxPendingHandshakes must not exceed maxConcurrentSessions");
        }
        io = Executors.newThreadPerTaskExecutor(threadFactory);
        handshakeDeadlines = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("fw-tls-deadline-", 0).factory());
        handshakeDeadlines.setRemoveOnCancelPolicy(true);
        this.maxSessions = maxSessions;
        this.maxPendingHandshakes = maxPendingHandshakes;
        sessionSlots = new Semaphore(maxSessions);
        handshakeSlots = new Semaphore(maxPendingHandshakes);
        outboundSlots = new Semaphore(maxOutboundSockets);
    }

    public void addHandshakeObserver(HandshakeObserver observer) {
        if (observer != null) handshakeObservers.addIfAbsent(observer);
    }

    public int maxConcurrentSessions() {
        return maxSessions;
    }

    public int maxPendingHandshakes() {
        return maxPendingHandshakes;
    }

    public static ForwardingTransport fromConfig() {
        var config = ForwardUtils.getCONFIG_MAP();
        int maxSessions = MapUtils.getInteger(config, "maxConcurrentSessions", DEFAULT_MAX_SESSIONS);
        int maxOutbound = MapUtils.getInteger(config, "maxOutboundSockets", maxSessions);
        // 只有 tunnel-server 的 TLS 入站需要握手池；客户端本地口继续只使用会话配额。
        int maxPending = ForwardUtils.getConfigSide() == ForwardUtils.ConfigSide.TUNNEL_RESPONSE
                ? pendingHandshakes(config, maxSessions) : defaultPendingHandshakes(maxSessions);
        log.info("[fw-socket] limits maxConcurrentSessions={} maxOutboundSockets={} maxPendingHandshakes={}",
                maxSessions, maxOutbound, maxPending);
        return new ForwardingTransport(maxSessions, maxOutbound, maxPending);
    }

    static int defaultPendingHandshakes(int maxSessions) {
        return Math.min(DEFAULT_MAX_PENDING_HANDSHAKES, Math.max(maxSessions, 1));
    }

    static int pendingHandshakes(Map<?, ?> config, int maxSessions) {
        int pending = MapUtils.getInteger(config, "maxPendingHandshakes", defaultPendingHandshakes(maxSessions));
        if (pending < 1) throw new IllegalArgumentException("maxPendingHandshakes must be positive");
        if (pending > maxSessions) {
            throw new IllegalArgumentException("maxPendingHandshakes must not exceed maxConcurrentSessions");
        }
        return pending;
    }

    public record Listener(int port, Thread thread) {
        public void await() throws InterruptedException {
            thread.join();
        }
    }

    public Listener listen(int port, int timeoutSeconds, Function<Session, IReader> readerFactory,
                           Runnable onBound, Runnable onStopped) throws IOException {
        return listen(new InetSocketAddress(port), timeoutSeconds, readerFactory, onBound, onStopped);
    }

    public Listener listen(int port, int timeoutSeconds, BiFunction<Session, IWriter, IReader> readerFactory,
                           Runnable onBound, Runnable onStopped) throws IOException {
        return listen(new InetSocketAddress(port), timeoutSeconds, readerFactory, onBound, onStopped);
    }

    public Listener listen(InetSocketAddress address, int timeoutSeconds, Function<Session, IReader> readerFactory,
                           Runnable onBound, Runnable onStopped) throws IOException {
        return listen(address, timeoutSeconds, (session, writer) -> readerFactory.apply(session), onBound, onStopped);
    }

    /** 创建入站 reader 时提供当前连接的回写通道。 */
    public Listener listen(InetSocketAddress address, int timeoutSeconds, BiFunction<Session, IWriter, IReader> readerFactory,
                           Runnable onBound, Runnable onStopped) throws IOException {
        int timeoutMillis = Math.multiplyExact(timeoutSeconds, 1000);
        if (timeoutMillis < 0) throw new IllegalArgumentException("Read timeout must not be negative");
        var listener = new ServerSocket();
        try {
            listener.bind(address);
        } catch (IOException | RuntimeException | Error e) {
            closeSocket(listener);
            throw e;
        }
        return startListener(listener, timeoutMillis, null, readerFactory, onBound, onStopped);
    }

    public Listener listenTls(InetSocketAddress address, int timeoutSeconds, ForwardingTls tls,
                              Function<Session, IReader> readerFactory, Runnable onBound, Runnable onStopped)
            throws IOException {
        return listenTls(address, timeoutSeconds, tls, (session, writer) -> readerFactory.apply(session), onBound, onStopped);
    }

    /** 仅在 TLS 和应用协议校验通过后，将当前连接的回写通道交给 reader 工厂。 */
    public Listener listenTls(InetSocketAddress address, int timeoutSeconds, ForwardingTls tls,
                              BiFunction<Session, IWriter, IReader> readerFactory, Runnable onBound, Runnable onStopped)
            throws IOException {
        int timeoutMillis = Math.multiplyExact(timeoutSeconds, 1000);
        if (timeoutMillis < 0) throw new IllegalArgumentException("Read timeout must not be negative");
        return startListener(tls.newListener(address), timeoutMillis, tls, readerFactory, onBound, onStopped);
    }

    private Listener startListener(ServerSocket listener, int timeoutMillis, ForwardingTls tls,
                                   BiFunction<Session, IWriter, IReader> readerFactory, Runnable onBound, Runnable onStopped)
            throws IOException {
        synchronized (lifecycle) {
            if (!closed) {
                listeners.add(listener);
                try {
                    Thread thread = Thread.ofPlatform().daemon(false).name("fw-accept-" + listener.getLocalPort())
                            .start(() -> accept(listener, timeoutMillis, tls, readerFactory, onBound, onStopped));
                    return new Listener(listener.getLocalPort(), thread);
                } catch (RuntimeException | Error e) {
                    listeners.remove(listener);
                    closeSocket(listener);
                    throw e;
                }
            }
        }
        closeSocket(listener);
        throw new IOException("Forwarding transport is closed");
    }

    private void accept(ServerSocket listener, int timeoutMillis, ForwardingTls tls,
                        BiFunction<Session, IWriter, IReader> readerFactory, Runnable onBound, Runnable onStopped) {
        // clientId 仅用于当前监听端口的会话追踪，不是跨端口或跨进程的全局 ID。
        AtomicInteger nextId = new AtomicInteger();
        try {
            onBound.run();
            while (!listener.isClosed()) {
                Socket socket = listener.accept();
                boolean pendingHandshake = tls != null;
                int clientId = nextId.updateAndGet(id -> id == Integer.MAX_VALUE ? 1 : id + 1);
                long startedAt = System.currentTimeMillis();
                Session session = admit(socket, clientId, pendingHandshake);
                if (session == null) {
                    if (pendingHandshake && !isClosed()) {
                        notifyHandshake(socket.getLocalPort(), clientId, peerOf(socket), startedAt, HANDSHAKE_QUOTA);
                    }
                    closeSocket(socket);
                    continue;
                }
                try {
                    session.startTask("inbound-task-ended", () -> {
                        AtomicBoolean recorded = new AtomicBoolean();
                        try {
                            // 先验证 TLS 和隧道协议，再换成转发名额；认证失败不会交付业务帧。
                            if (tls != null) {
                                var secureSocket = (SSLSocket) socket;
                                try {
                                    handshake(secureSocket, tls.handshakeTimeoutMillis);
                                    verifyTunnel(secureSocket, tls, session.id);
                                } catch (SocketTimeoutException e) {
                                    recordHandshake(recorded, session, startedAt, HANDSHAKE_TIMEOUT);
                                    throw e;
                                } catch (IOException e) {
                                    recordHandshake(recorded, session, startedAt, HANDSHAKE_FAILED);
                                    throw e;
                                }
                                if (!session.promoteToForwarding()) {
                                    recordHandshake(recorded, session, startedAt, HANDSHAKE_SESSION_QUOTA);
                                    return;
                                }
                                recordHandshake(recorded, session, startedAt, HANDSHAKE_ACCEPTED);
                            }
                            socket.setSoTimeout(timeoutMillis);
                            var writer = new SocketWriter(socket, session, "inbound");
                            if (log.isDebugEnabled()) writer.debugOpen(timeoutMillis);
                            read(readerFactory.apply(session, writer), writer, tls == null);
                        } catch (IOException e) {
                            if (tls != null) recordHandshake(recorded, session, startedAt, HANDSHAKE_FAILED);
                            // 监听继续运行；当前任务的 finally 会关闭会话并归还配额。
                            if (log.isDebugEnabled()) {
                                log.debug("[fw-socket] admission-failed listenPort={} clientId={} local={} remote={} cause={}",
                                        session.listenPort, session.id, socket.getLocalSocketAddress(),
                                        socket.getRemoteSocketAddress(), e.getClass().getSimpleName());
                            }
                        }
                    });
                } catch (RejectedExecutionException e) {
                    if (pendingHandshake) {
                        notifyHandshake(session.listenPort, session.id, peerOf(socket), startedAt, HANDSHAKE_CLOSED);
                    }
                    session.close("inbound-task-rejected");
                } catch (RuntimeException | Error e) {
                    session.close("inbound-task-start-failed");
                    throw e;
                }
            }
        } catch (IOException e) {
            if (!listener.isClosed()) log.error("[fw-socket] accept failed port={}", listener.getLocalPort(), e);
        } finally {
            closeSocket(listener);
            synchronized (lifecycle) {
                listeners.remove(listener);
            }
            onStopped.run();
        }
    }

    private void handshake(SSLSocket socket, int timeoutMillis) throws IOException {
        socket.setSoTimeout(timeoutMillis);
        // SO_TIMEOUT 只约束单次读取。另设整体 deadline，并用 finished 决定由握手线程还是超时任务收尾。
        // 超时任务把关闭操作交给虚拟线程，避免单个 socket 的关闭阻塞其他握手的计时。
        AtomicBoolean finished = new AtomicBoolean();
        final java.util.concurrent.ScheduledFuture<?> deadline;
        try {
            deadline = handshakeDeadlines.schedule(() -> {
                if (finished.compareAndSet(false, true)) {
                    Thread.startVirtualThread(() -> closeSocket(socket));
                }
            }, timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            throw new IOException("Forwarding transport is closed", e);
        }
        try {
            socket.startHandshake();
        } catch (IOException e) {
            if (!finished.compareAndSet(false, true)) {
                var timeout = new SocketTimeoutException("TLS handshake timed out");
                timeout.initCause(e);
                throw timeout;
            }
            throw e;
        } finally {
            deadline.cancel(false);
        }
        if (!finished.compareAndSet(false, true)) throw new SocketTimeoutException("TLS handshake timed out");
    }

    private static void verifyTunnel(SSLSocket socket, ForwardingTls tls, int id) throws IOException {
        var session = tls.verifyNegotiatedSession(socket);
        if (log.isDebugEnabled()) {
            log.debug("[fw-socket] tls-negotiated side={} clientId={} wireProtocol={} tlsVersion={} cipherSuite={} alpn={}",
                    socket.getUseClientMode() ? "request" : "hub", id, tls.wireProtocol(),
                    session.getProtocol(), session.getCipherSuite(), socket.getApplicationProtocol());
        }
    }

    private Session admit(Socket socket, int id, boolean pendingHandshake) {
        synchronized (lifecycle) {
            if (closed) return null;
            Semaphore slots = pendingHandshake ? handshakeSlots : sessionSlots;
            if (slots.tryAcquire()) {
                Session session = new Session(socket, id, pendingHandshake);
                sessions.add(session);
                return session;
            }
        }
        if (pendingHandshake) recordRejection(rejectedHandshakes, "handshake", socket.getLocalPort());
        else recordRejection(rejectedSessions, "session", socket.getLocalPort());
        return null;
    }

    private static void recordRejection(AtomicLong counter, String resource, int port) {
        long count = counter.incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.warn("[fw-socket] capacity reached resource={} listenPort={} totalRejected={}", resource, port, count);
        }
    }

    public int activeSessions() {
        synchronized (lifecycle) {
            return sessions.size();
        }
    }

    public int pendingHandshakes() {
        synchronized (lifecycle) {
            int pending = 0;
            for (Session session : sessions) {
                if (session.holdsHandshakePermit()) pending++;
            }
            return pending;
        }
    }

    public int forwardingSessions() {
        synchronized (lifecycle) {
            int forwarding = 0;
            for (Session session : sessions) {
                if (session.holdsSessionPermit()) forwarding++;
            }
            return forwarding;
        }
    }

    public long rejectedSessions() {
        return rejectedSessions.get();
    }

    public long rejectedHandshakes() {
        return rejectedHandshakes.get();
    }

    public long rejectedOutbound() {
        return rejectedOutbound.get();
    }

    public record HandshakeEvent(int listenPort, int clientId, String peer, long startedAt, long finishedAt,
                                 String outcome) {
    }

    @FunctionalInterface
    public interface HandshakeObserver {
        void handshakeFinished(HandshakeEvent event);
    }

    @Override
    public void close() {
        List<ServerSocket> listenerSnapshot;
        List<Session> sessionSnapshot;
        synchronized (lifecycle) {
            if (closed) return;
            closed = true;
            listenerSnapshot = List.copyOf(listeners);
            sessionSnapshot = List.copyOf(sessions);
        }
        // 锁内先阻止新连接登记；锁外关闭 socket，让阻塞中的 accept/read 退出。
        listenerSnapshot.forEach(ForwardingTransport::closeSocket);
        sessionSnapshot.forEach(session -> session.close("transport-shutdown"));
        handshakeDeadlines.shutdownNow();
        io.shutdown();
    }

    /**
     * 一条入站连接和它建立的所有出站连接。任意读任务结束时会关闭整组连接，
     * 不保留 TCP 半关闭状态。会话许可直到 socket 清理完且所有读任务退出才归还。
     */
    public final class Session implements AutoCloseable {
        private final Socket inbound;
        private final int listenPort;
        private final int id;
        private final Set<Socket> outbound = new HashSet<>();
        private int tasks;
        private boolean closing;
        private boolean socketsClosed;
        /** 当前占用的入站许可：握手中、已转发，或提升失败后已释放。 */
        private Permit permit;

        private Session(Socket inbound, int id, boolean pendingHandshake) {
            this.inbound = inbound;
            this.listenPort = inbound.getLocalPort();
            this.id = id;
            this.permit = pendingHandshake ? Permit.HANDSHAKE : Permit.SESSION;
        }

        private boolean holdsHandshakePermit() {
            return permit == Permit.HANDSHAKE;
        }

        private boolean holdsSessionPermit() {
            return permit == Permit.SESSION;
        }

        /**
         * 握手和协议校验通过后，先归还握手名额，再申请转发名额。
         * 转发名额不足时立即失败，不把已认证连接退回握手池排队。
         */
        private boolean promoteToForwarding() {
            synchronized (lifecycle) {
                if (permit != Permit.HANDSHAKE) return permit == Permit.SESSION;
                handshakeSlots.release();
                permit = Permit.NONE;
                if (closed || !sessionSlots.tryAcquire()) {
                    if (!closed) recordRejection(rejectedSessions, "session", listenPort);
                    return false;
                }
                permit = Permit.SESSION;
                return true;
            }
        }

        /** Called by the inbound reader to open a bounded outbound channel. */
        public IWriter connect(String host, int port, IReader reader) throws IOException {
            return connect(host, port, reader, null);
        }

        /** Opens a mutually authenticated outbound Hub channel before handing out a writer. */
        public IWriter connectTls(String host, int port, IReader reader, ForwardingTls tls) throws IOException {
            return connect(host, port, reader, java.util.Objects.requireNonNull(tls));
        }

        private IWriter connect(String host, int port, IReader reader, ForwardingTls tls) throws IOException {
            // 先占用配额再创建 socket；配额不足只终止当前会话，不影响其他会话。
            if (!outboundSlots.tryAcquire()) {
                recordRejection(rejectedOutbound, "outbound", inbound.getLocalPort());
                close("outbound-limit");
                throw new IOException("Outbound connection limit reached");
            }
            Socket socket = null;
            boolean registered = false;
            String phase = "socket-setup";
            try {
                socket = tls == null ? new Socket() : tls.newClientSocket();
                synchronized (this) {
                    if (closing) throw new IOException("Forwarding session is closed");
                    // connect 之前先登记，关闭会话时也能唤醒仍在建连的 socket。
                    outbound.add(socket);
                    registered = true;
                }
                phase = "tcp-connect";
                int connectTimeout = tls == null ? 0 : tls.connectTimeoutMillis;
                if (log.isDebugEnabled()) {
                    log.debug("[fw-socket] connect-start listenPort={} clientId={} host={} port={} tls={} timeoutMs={}",
                            listenPort, id, host, port, tls != null, connectTimeout);
                }
                socket.connect(new InetSocketAddress(host, port), connectTimeout);
                if (log.isDebugEnabled()) {
                    log.debug("[fw-socket] tcp-connected listenPort={} clientId={} local={} remote={}",
                            listenPort, id, socket.getLocalSocketAddress(), socket.getRemoteSocketAddress());
                }
                if (tls != null) {
                    phase = "tls-handshake";
                    var secureSocket = (SSLSocket) socket;
                    handshake(secureSocket, tls.handshakeTimeoutMillis);
                    ForwardingTls.requireServerSan(secureSocket, host);
                    verifyTunnel(secureSocket, tls, id);
                    // 握手读超时只服务于握手阶段，不能沿用到已建立的 Hub 回读链路。
                    socket.setSoTimeout(0);
                }
                phase = "outbound-reader-setup";
                var writer = new SocketWriter(socket, this, "outbound");
                if (log.isDebugEnabled()) writer.debugOpen(0);
                startTask("outbound-task-ended", () -> read(reader, writer, false));
                return writer;
            } catch (IOException | RuntimeException | Error e) {
                if (log.isDebugEnabled()) {
                    log.debug("[fw-socket] connect-failed listenPort={} clientId={} host={} port={} phase={} cause={}",
                            listenPort, id, host, port, phase, e.getClass().getSimpleName());
                }
                // 登记前由当前方法回收；登记后统一交给 Session.close()，避免同一许可被释放两次。
                if (!registered) {
                    closeSocket(socket);
                    outboundSlots.release();
                }
                close("outbound-connect-failed");
                throw e;
            }
        }

        private synchronized void startTask(String closeReason, Runnable task) {
            if (closing) throw new RejectedExecutionException("Forwarding session is closed");
            // 必须先记账：任务提交后可能立刻执行并退出。
            tasks++;
            try {
                io.execute(() -> {
                    try {
                        task.run();
                    } finally {
                        close(closeReason);
                        synchronized (this) {
                            tasks--;
                            releaseIfFinished();
                        }
                    }
                });
            } catch (RuntimeException | Error e) {
                tasks--;
                throw e;
            }
        }

        @Override
        public void close() {
            close("explicit");
        }

        private void close(String reason) {
            List<Socket> sockets;
            synchronized (this) {
                if (closing) return;
                closing = true;
                sockets = List.copyOf(outbound);
                outbound.clear();
            }
            if (log.isDebugEnabled()) {
                log.debug("[fw-socket] session-close listenPort={} clientId={} peer={} reason={} outboundCount={}",
                        listenPort, id, inbound.getRemoteSocketAddress(), reason, sockets.size());
            }
            closeSocket(inbound);
            sockets.forEach(ForwardingTransport::closeSocket);
            outboundSlots.release(sockets.size());
            synchronized (this) {
                socketsClosed = true;
                releaseIfFinished();
            }
        }

        // 调用者持有会话锁；只在这里短暂取得生命周期锁做登记回收，不执行网络 I/O。
        private void releaseIfFinished() {
            if (!socketsClosed || tasks != 0) return;
            synchronized (lifecycle) {
                if (!sessions.remove(this)) return;
                if (permit == Permit.HANDSHAKE) handshakeSlots.release();
                else if (permit == Permit.SESSION) sessionSlots.release();
                permit = Permit.NONE;
            }
        }
    }

    private enum Permit { NONE, HANDSHAKE, SESSION }

    private static void read(IReader reader, SocketWriter channel, boolean initialRead) {
        Socket socket = channel.socket;
        if (reader == null || socket.isClosed()) return;
        int id = channel.clientId;
        boolean began = false;
        String outcome = "reader-aborted";
        try {
            var input = socket.getInputStream();
            began = true;
            if (reader.begin(id, channel.getServerHost(), channel.getServerPort()) == -1) {
                outcome = "begin-rejected";
                return;
            }
            byte[] buffer = new byte[ForwardUtils.BUFF_CACHE_SIZE];
            // 非 TLS 入站监听可先发出长度为 0 的合成回调；不是 socket EOF。
            // request 借它发送空首帧，使实际目标可以先于本地客户端发送数据。
            if (initialRead && reader.read(id, buffer, 0) == -1) {
                outcome = "initial-callback-stopped";
                return;
            }
            for (int length; (length = input.read(buffer)) != -1; ) {
                if (log.isDebugEnabled()) channel.debug("socket-rx", length, null);
                if (reader.read(id, buffer, length) == -1) {
                    outcome = "read-callback-stopped";
                    return;
                }
            }
            outcome = "eof";
        } catch (Exception e) {
            outcome = e.getClass().getSimpleName();
            if (began) {
                reader.error(id, e);
            } else if (!SocketQuietErrors.isBenignClose(e)) {
                log.debug("[fw-socket] reader setup failed clientId={}", id, e);
            }
        } finally {
            if (log.isDebugEnabled()) channel.debug("read-end", -1, outcome);
            if (began) reader.end(id);
        }
    }

    private boolean isClosed() {
        synchronized (lifecycle) {
            return closed;
        }
    }

    private void recordHandshake(AtomicBoolean recorded, Session session, long startedAt, String outcome) {
        if (recorded.compareAndSet(false, true)) {
            notifyHandshake(session.listenPort, session.id, peerOf(session.inbound), startedAt, outcome);
        }
    }

    private void notifyHandshake(int listenPort, int clientId, String peer, long startedAt, String outcome) {
        if (handshakeObservers.isEmpty()) return;
        HandshakeEvent event = new HandshakeEvent(listenPort, clientId, peer, startedAt,
                System.currentTimeMillis(), outcome);
        for (HandshakeObserver observer : handshakeObservers) {
            try {
                observer.handshakeFinished(event);
            } catch (RuntimeException e) {
                log.debug("[fw-socket] handshake-observer-failed listenPort={} clientId={} cause={}",
                        listenPort, clientId, e.getClass().getSimpleName());
            }
        }
    }

    private static String peerOf(Socket socket) {
        if (socket == null) return "-";
        SocketAddress address = socket.getRemoteSocketAddress();
        if (address instanceof InetSocketAddress inet) {
            String host = inet.getAddress() == null ? inet.getHostString() : inet.getAddress().getHostAddress();
            return host + ":" + inet.getPort();
        }
        return address == null ? "-" : address.toString();
    }

    private static void closeSocket(Closeable socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException e) {
            log.debug("[fw-socket] close failed", e);
        }
    }

    private static final class SocketWriter implements IWriter {
        private static final String CHANNEL_EVENT = "[fw-socket] {} listenPort={} clientId={} leg={} local={} remote={}";

        private final Socket socket;
        private final OutputStream output;
        private final int listenPort;
        private final int clientId;
        private final String leg;
        // 关闭后 Socket 可能不再返回本地地址；保留打开时的地址用于两端日志关联。
        private final SocketAddress local;
        private final SocketAddress remote;
        // 多个目标读任务可能共用同一个回程 writer；每次写入持锁，保证不同帧的字节不交错。
        private final ReentrantLock writeLock = new ReentrantLock();

        private SocketWriter(Socket socket, Session session, String leg) throws IOException {
            this.socket = socket;
            this.output = socket.getOutputStream();
            this.listenPort = session.listenPort;
            this.clientId = session.id;
            this.leg = leg;
            boolean debug = log.isDebugEnabled();
            this.local = debug ? socket.getLocalSocketAddress() : null;
            this.remote = debug ? socket.getRemoteSocketAddress() : null;
        }

        private LoggingEventBuilder channelEvent(String event) {
            return log.atDebug()
                    .addArgument(event).addArgument(listenPort).addArgument(clientId).addArgument(leg)
                    .addArgument(local).addArgument(remote);
        }

        private void debugOpen(int timeoutMillis) {
            channelEvent("channel-open").addArgument(timeoutMillis).log(CHANNEL_EVENT + " readTimeoutMs={}");
        }

        private void debug(String event, int bytes, String reason) {
            var entry = channelEvent(event);
            if (reason == null) {
                entry.addArgument(bytes).log(CHANNEL_EVENT + " bytes={}");
            } else if (bytes < 0) {
                entry.addArgument(reason).log(CHANNEL_EVENT + " reason={}");
            } else {
                entry.addArgument(bytes).addArgument(reason).log(CHANNEL_EVENT + " bytes={} reason={}");
            }
        }

        @Override
        public void write(int clientId, byte[] bytes, int length) {
            writeLock.lock();
            try {
                output.write(bytes, 0, length);
            } catch (IOException e) {
                if (log.isDebugEnabled()) debug("socket-tx-failed", length, e.getClass().getSimpleName());
                throw new UncheckedIOException(e);
            } finally {
                writeLock.unlock();
            }
            if (log.isDebugEnabled()) debug("socket-tx", length, null);
        }

        @Override
        public void closeSocket(int clientId) {
            ForwardingTransport.closeSocket(socket);
        }

        @Override
        public String getServerHost() {
            return socket.getInetAddress().getHostAddress();
        }

        @Override
        public int getServerPort() {
            return socket.getPort();
        }
    }
}
