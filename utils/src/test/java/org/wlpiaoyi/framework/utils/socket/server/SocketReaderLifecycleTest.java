package org.wlpiaoyi.framework.utils.socket.server;

import org.junit.Test;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;
import org.wlpiaoyi.framework.utils.socket.client.SocketClient;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.Assert.*;

public class SocketReaderLifecycleTest {
    private static final int CLIENT_ID = 7;
    private static final int PAYLOAD = 42;
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    @Test
    public void outboundReaderReceivesWriterBeforeAnyData() throws Exception {
        try (var listener = new ServerSocket(0, 1, LOOPBACK)) {
            listener.setSoTimeout(5000);
            var reader = new EchoReader();
            var client = new SocketClient(LOOPBACK.getHostAddress(), listener.getLocalPort(), 5, CLIENT_ID, 32, reader);
            client.connect();
            try (var peer = listener.accept()) {
                reader.writer = client.getWriter();
                peer.setSoTimeout(5000);
                peer.getOutputStream().write(PAYLOAD);
                peer.shutdownOutput();
                client.syncRun(null);
                assertEquals(PAYLOAD, peer.getInputStream().read());
                assertEquals(0, reader.initialReads);
                assertEquals(1, reader.dataReads);
            } finally {
                client.disConnect();
            }
        }
    }

    @Test
    public void inboundReaderReceivesWriterBeforeTheEmptyFirstRead() throws Exception {
        try (var listener = new ServerSocket(0, 1, LOOPBACK);
             var peer = new Socket(LOOPBACK, listener.getLocalPort());
             var accepted = listener.accept()) {
            peer.setSoTimeout(5000);
            accepted.setSoTimeout(5000);
            var server = SocketServer.build(0, 32, 5).setLoadReaderWithWriter((clientId, writer) -> {
                assertEquals(CLIENT_ID, clientId);
                var reader = new EchoReader();
                reader.writer = writer;
                return reader;
            });
            var reader = (EchoReader) server.loadReader(accepted, CLIENT_ID);
            var runner = new ClientRunner(accepted, CLIENT_ID, reader, 32);
            assertEquals(0, runner.begin());

            peer.getOutputStream().write(PAYLOAD);
            peer.shutdownOutput();
            runner.run("test", null);

            assertEquals(PAYLOAD, peer.getInputStream().read());
            assertEquals(1, reader.initialReads);
            assertEquals(1, reader.dataReads);
        }
    }

    private static final class EchoReader implements IReader {
        private IWriter writer;
        private int initialReads;
        private int dataReads;

        @Override public int begin(int clientId, String host, int port) {
            assertEquals(CLIENT_ID, clientId);
            return 0;
        }

        @Override public int read(int clientId, byte[] bytes, int length) {
            assertNotNull(writer);
            if (length == 0) {
                initialReads++;
            } else {
                dataReads++;
                writer.write(clientId, bytes, length);
            }
            return 0;
        }

        @Override public void error(int clientId, Exception e) {
            throw new AssertionError(e);
        }

        @Override public void end(int clientId) {}
    }
}
