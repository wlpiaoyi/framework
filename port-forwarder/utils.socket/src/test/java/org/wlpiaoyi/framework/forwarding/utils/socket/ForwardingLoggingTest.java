package org.wlpiaoyi.framework.forwarding.utils.socket;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import org.junit.After;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.utils.socket.IReader;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ForwardingLoggingTest {
    private LoggerContext context;

    @After
    public void restoreLogging() {
        if (context != null) context.reset();
    }

    @Test
    public void nonLogsModeKeepsOnlyErrorOutput() {
        context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();

        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.INFO);
        context.getLogger("org.wlpiaoyi.framework.forwarding").setLevel(Level.INFO);

        ListAppender<ILoggingEvent> console = new ListAppender<>();
        console.setName("console");
        console.setContext(context);
        console.start();
        root.addAppender(console);

        RecordingAppender infoFile = new RecordingAppender();
        infoFile.setName("file_info");
        infoFile.setContext(context);
        infoFile.start();
        root.addAppender(infoFile);

        RecordingAppender errorFile = new RecordingAppender();
        errorFile.setName("file_error");
        errorFile.setContext(context);
        errorFile.start();
        root.addAppender(errorFile);

        ForwardingLogging.apply(false, true);

        var log = LoggerFactory.getLogger("org.wlpiaoyi.framework.forwarding.request.Server");
        log.debug("details");
        log.info("normal");
        log.warn("warning");
        log.error("failure");

        assertEquals(Level.ERROR, root.getLevel());
        assertNull(root.getAppender("file_info"));
        assertTrue(infoFile.messages.isEmpty());
        assertEquals(List.of("failure"), messages(console));
        assertEquals(List.of("failure"), errorFile.messages);
    }

    @Test
    public void logsModeTogglesDebugForBothForwardingSidesAndSharedTransport() {
        context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        var root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.INFO);
        var console = new ListAppender<ILoggingEvent>();
        console.setContext(context);
        console.start();
        root.addAppender(console);

        var request = context.getLogger("org.wlpiaoyi.framework.forwarding.request.ServerReader");
        var response = context.getLogger("org.wlpiaoyi.framework.forwarding.response.ServerReader");
        var transport = context.getLogger(ForwardingTransport.class);
        var unrelated = context.getLogger("org.other.Dependency");

        ForwardingLogging.apply(true, false);
        request.debug("disabled");
        request.info("normal");
        ForwardingLogging.apply(true, true);
        request.debug("request");
        response.debug("response");
        transport.debug("transport");
        unrelated.debug("unrelated");
        assertEquals(Level.INFO, root.getLevel());
        assertFalse(unrelated.isDebugEnabled());
        ForwardingLogging.apply(true, false);
        response.debug("disabled again");
        assertEquals(List.of("normal", "request", "response", "transport"), messages(console));
    }

    @Test
    public void transportLogsTrafficMetadataAndEofWithoutPayload() throws Exception {
        context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        var appender = new ListAppender<ILoggingEvent>();
        appender.setContext(context);
        appender.start();
        context.getLogger(ForwardingTransport.class).addAppender(appender);
        ForwardingLogging.apply(true, true);

        String payload = "sample-payload-not-for-logs";
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        try (var transport = new ForwardingTransport(1, 1)) {
            int port = transport.listen(new InetSocketAddress("127.0.0.1", 0), 5, (session, writer) -> new IReader() {
                @Override public int begin(int id, String host, int port) { return 0; }
                @Override public void error(int id, Exception failure) { throw new AssertionError(failure); }
                @Override public void end(int id) {}
                @Override public int read(int id, byte[] input, int length) {
                    if (length > 0) writer.write(id, input, length);
                    return 0;
                }
            }, () -> {}, () -> {}).port();
            int peerPort;
            try (var client = new Socket("127.0.0.1", port)) {
                peerPort = client.getLocalPort();
                client.setSoTimeout(5000);
                client.getOutputStream().write(bytes);
                assertArrayEquals(bytes, client.getInputStream().readNBytes(bytes.length));
                client.shutdownOutput();
                assertEquals(-1, client.getInputStream().read());
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (transport.activeSessions() != 0 && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(0, transport.activeSessions());

            var output = messages(appender);
            String channel = "listenPort=" + port + " clientId=1 leg=inbound local=/127.0.0.1:" + port
                    + " remote=/127.0.0.1:" + peerPort;
            assertTrue(output.contains("[fw-socket] channel-open " + channel + " readTimeoutMs=5000"));
            assertTrue(output.contains("[fw-socket] read-end " + channel + " reason=eof"));
            assertTrue(output.stream().anyMatch(line -> line.contains("reason=inbound-task-ended")));
            for (String event : List.of("socket-rx", "socket-tx")) {
                String prefix = "[fw-socket] " + event + " " + channel + " bytes=";
                int count = output.stream().filter(line -> line.startsWith(prefix))
                        .mapToInt(line -> Integer.parseInt(line.substring(prefix.length()))).sum();
                assertEquals(event, bytes.length, count);
            }
            assertTrue(output.stream().noneMatch(line -> line.contains(payload)));
        }
    }

    private static List<String> messages(ListAppender<ILoggingEvent> appender) {
        List<String> messages = new ArrayList<>();
        for (ILoggingEvent event : appender.list) messages.add(event.getFormattedMessage());
        return messages;
    }

    private static final class RecordingAppender extends AppenderBase<ILoggingEvent> {
        private final List<String> messages = new ArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            messages.add(event.getFormattedMessage());
        }
    }
}
