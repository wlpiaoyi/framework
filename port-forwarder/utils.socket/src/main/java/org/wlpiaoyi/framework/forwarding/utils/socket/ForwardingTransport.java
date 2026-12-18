package org.wlpiaoyi.framework.forwarding.utils.socket;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.utils.MapUtils;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/** Per-process transport: independent accept loops and one virtual thread per admitted read task. */
@Slf4j
public final class ForwardingTransport implements AutoCloseable {
    public static final int DEFAULT_MAX_SESSIONS = 128;

    private final ExecutorService io;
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
        int timeoutMillis = Math.multiplyExact(timeoutSeconds, 1000);
        if (timeoutMillis < 0) throw new IllegalArgumentException("Read timeout must not be negative");
        var listener = new ServerSocket(port);
        synchronized (lifecycle) {
            if (!closed) {
                listeners.add(listener);
                try {
                    Thread thread = Thread.ofPlatform().daemon(false).name("fw-accept-" + listener.getLocalPort())
                            .start(() -> accept(listener, timeoutMillis, readerFactory, onBound, onStopped));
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

    private void accept(ServerSocket listener, int timeoutMillis, Function<Session, IReader> readerFactory,
                        Runnable onBound, Runnable onStopped) {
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
                            socket.setSoTimeout(timeoutMillis);
                            read(socket, session.id, readerFactory.apply(session), null, true);
                        } catch (IOException e) {
                            if (!socket.isClosed()) log.warn("[fw-socket] admission failed", e);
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
            // Reserve capacity before opening or connecting the socket.
            if (!outboundSlots.tryAcquire()) {
                recordRejection(rejectedOutbound, "outbound", inbound.getLocalPort());
                close();
                throw new IOException("Outbound connection limit reached");
            }
            Socket socket = null;
            boolean registered = false;
            try {
                socket = new Socket();
                synchronized (this) {
                    if (closing) throw new IOException("Forwarding session is closed");
                    outbound.add(socket);
                    registered = true;
                }
                socket.connect(new InetSocketAddress(host, port));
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
