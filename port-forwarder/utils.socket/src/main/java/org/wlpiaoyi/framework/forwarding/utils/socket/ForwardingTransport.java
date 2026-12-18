package org.wlpiaoyi.framework.forwarding.utils.socket;

import lombok.extern.slf4j.Slf4j;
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
import java.net.SocketTimeoutException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
import java.util.function.Function;

/** Per-process transport: independent accept loops and one virtual thread per admitted read task. */
@Slf4j
public final class ForwardingTransport implements AutoCloseable {
    public static final int DEFAULT_MAX_SESSIONS = 128;

    private final ExecutorService io;
    private final ScheduledThreadPoolExecutor handshakeDeadlines;
    private final Semaphore sessionSlots;
    private final Semaphore outboundSlots;
    private final AtomicLong rejectedSessions = new AtomicLong();
    private final AtomicLong rejectedOutbound = new AtomicLong();
    private final Set<ServerSocket> listeners = new HashSet<>();
    private final Set<Session> sessions = new HashSet<>();
    private final Object lifecycle = new Object();
    private boolean closed;

    public ForwardingTransport(int maxSessions, int maxOutboundSockets) {
        this(maxSessions, maxOutboundSockets, Thread.ofVirtual().name("fw-io-", 0).factory());
    }

    ForwardingTransport(int maxSessions, int maxOutboundSockets, ThreadFactory threadFactory) {
        if (maxSessions < 1 || maxOutboundSockets < 1) {
            throw new IllegalArgumentException("Connection limits must be positive");
        }
        io = Executors.newThreadPerTaskExecutor(threadFactory);
        handshakeDeadlines = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("fw-tls-deadline-", 0).factory());
        handshakeDeadlines.setRemoveOnCancelPolicy(true);
        sessionSlots = new Semaphore(maxSessions);
        outboundSlots = new Semaphore(maxOutboundSockets);
    }

    public static ForwardingTransport fromConfig() {
        var config = ForwardUtils.getCONFIG_MAP();
        int maxSessions = MapUtils.getInteger(config, "maxConcurrentSessions", DEFAULT_MAX_SESSIONS);
        int maxOutbound = MapUtils.getInteger(config, "maxOutboundSockets", maxSessions);
        log.info("[fw-socket] limits maxConcurrentSessions={} maxOutboundSockets={}", maxSessions, maxOutbound);
        return new ForwardingTransport(maxSessions, maxOutbound);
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

    public Listener listen(InetSocketAddress address, int timeoutSeconds, Function<Session, IReader> readerFactory,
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
        int timeoutMillis = Math.multiplyExact(timeoutSeconds, 1000);
        if (timeoutMillis < 0) throw new IllegalArgumentException("Read timeout must not be negative");
        return startListener(tls.newListener(address), timeoutMillis, tls, readerFactory, onBound, onStopped);
    }

    private Listener startListener(ServerSocket listener, int timeoutMillis, ForwardingTls tls,
                                   Function<Session, IReader> readerFactory, Runnable onBound, Runnable onStopped)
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
                        Function<Session, IReader> readerFactory, Runnable onBound, Runnable onStopped) {
        AtomicInteger nextId = new AtomicInteger();
        try {
            onBound.run();
            while (!listener.isClosed()) {
                Socket socket = listener.accept();
                Session session = admit(socket, nextId.updateAndGet(id -> id == Integer.MAX_VALUE ? 1 : id + 1));
                if (session == null) {
                    closeSocket(socket);
                    continue;
                }
                try {
                    session.startTask(() -> {
                        try {
                            if (tls != null) {
                                var secureSocket = (SSLSocket) socket;
                                handshake(secureSocket, tls.handshakeTimeoutMillis);
                                verifyTunnel(secureSocket, tls, session.id);
                            }
                            socket.setSoTimeout(timeoutMillis);
                            read(socket, session.id, readerFactory.apply(session), null, tls == null);
                        } catch (IOException e) {
                            log.debug("[fw-socket] admission failed clientId={} cause={}",
                                    session.id, e.getClass().getSimpleName());
                        }
                    });
                } catch (RejectedExecutionException e) {
                    session.close();
                } catch (RuntimeException | Error e) {
                    session.close();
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
        // SO_TIMEOUT only bounds each individual read, not the entire handshake.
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

    private Session admit(Socket socket, int id) {
        synchronized (lifecycle) {
            if (closed) return null;
            if (sessionSlots.tryAcquire()) {
                Session session = new Session(socket, id);
                sessions.add(session);
                return session;
            }
        }
        recordRejection(rejectedSessions, "session", socket.getLocalPort());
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

    public long rejectedSessions() {
        return rejectedSessions.get();
    }

    public long rejectedOutbound() {
        return rejectedOutbound.get();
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
        listenerSnapshot.forEach(ForwardingTransport::closeSocket);
        sessionSnapshot.forEach(Session::close);
        handshakeDeadlines.shutdownNow();
        io.shutdown();
    }

    public final class Session implements AutoCloseable {
        private final Socket inbound;
        private final int id;
        private final Set<Socket> outbound = new HashSet<>();
        private int tasks;
        private boolean closing;
        private boolean socketsClosed;

        private Session(Socket inbound, int id) {
            this.inbound = inbound;
            this.id = id;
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
            // Reserve capacity before opening or connecting the socket.
            if (!outboundSlots.tryAcquire()) {
                recordRejection(rejectedOutbound, "outbound", inbound.getLocalPort());
                close();
                throw new IOException("Outbound connection limit reached");
            }
            Socket socket = null;
            boolean registered = false;
            try {
                socket = tls == null ? new Socket() : tls.newClientSocket();
                synchronized (this) {
                    if (closing) throw new IOException("Forwarding session is closed");
                    outbound.add(socket);
                    registered = true;
                }
                socket.connect(new InetSocketAddress(host, port), tls == null ? 0 : tls.connectTimeoutMillis);
                if (tls != null) {
                    var secureSocket = (SSLSocket) socket;
                    handshake(secureSocket, tls.handshakeTimeoutMillis);
                    ForwardingTls.requireServerSan(secureSocket, host);
                    verifyTunnel(secureSocket, tls, id);
                    socket.setSoTimeout(0);
                }
                IWriter writer = new SocketWriter(socket);
                Socket connected = socket;
                startTask(() -> read(connected, id, reader, writer, false));
                return writer;
            } catch (IOException | RuntimeException | Error e) {
                if (!registered) {
                    closeSocket(socket);
                    outboundSlots.release();
                }
                close();
                throw e;
            }
        }

        private synchronized void startTask(Runnable task) {
            if (closing) throw new RejectedExecutionException("Forwarding session is closed");
            tasks++;
            try {
                io.execute(() -> {
                    try {
                        task.run();
                    } finally {
                        close();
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
            List<Socket> sockets;
            synchronized (this) {
                if (closing) return;
                closing = true;
                sockets = List.copyOf(outbound);
                outbound.clear();
            }
            closeSocket(inbound);
            sockets.forEach(ForwardingTransport::closeSocket);
            outboundSlots.release(sockets.size());
            synchronized (this) {
                socketsClosed = true;
                releaseIfFinished();
            }
        }

        // Called with this session's lock held. No network I/O under either lock.
        private void releaseIfFinished() {
            if (!socketsClosed || tasks != 0) return;
            synchronized (lifecycle) {
                if (sessions.remove(this)) sessionSlots.release();
            }
        }
    }

    private static void read(Socket socket, int id, IReader reader, IWriter existingWriter, boolean initialRead) {
        if (reader == null || socket.isClosed()) return;
        boolean began = false;
        try {
            IWriter writer = existingWriter != null ? existingWriter : new SocketWriter(socket);
            var input = socket.getInputStream();
            began = true;
            if (reader.begin(id, writer.getServerHost(), writer.getServerPort()) == -1) return;
            byte[] buffer = new byte[ForwardUtils.BUFF_CACHE_SIZE];
            // Preserve the request-side empty first message that opens the target connection.
            if (initialRead && reader.read(writer, id, buffer, 0) == -1) return;
            for (int length; (length = input.read(buffer)) != -1; ) {
                if (reader.read(writer, id, buffer, length) == -1) return;
            }
        } catch (Exception e) {
            if (began) {
                reader.error(id, e);
            } else if (!SocketQuietErrors.isBenignClose(e)) {
                log.debug("[fw-socket] reader setup failed clientId={}", id, e);
            }
        } finally {
            if (began) reader.end(id);
        }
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
        private final Socket socket;
        private final OutputStream output;
        // A Hub connection can receive responses from multiple targets. Keep each frame contiguous.
        private final ReentrantLock writeLock = new ReentrantLock();

        private SocketWriter(Socket socket) throws IOException {
            this.socket = socket;
            this.output = socket.getOutputStream();
        }

        @Override
        public void write(int clientId, byte[] bytes, int length) {
            writeLock.lock();
            try {
                output.write(bytes, 0, length);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } finally {
                writeLock.unlock();
            }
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
