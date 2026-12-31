package org.wlpiaoyi.framework.tunnel.server.web;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class TokenStoreTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void createWritesFileThenAcceptsNewToken() throws Exception {
        Path file = writeTokens();
        TokenStore store = new TokenStore(file);
        store.create("beta", true, 22L);
        assertTrue(ForwardingRequestTokens.authorize(22L).accepted());
        String json = Files.readString(file);
        assertTrue(json.contains("beta"));
        assertTrue(json.contains("22"));
        assertEquals("******7890", TokenStore.mask(1234567890L));
    }

    @Test
    public void disableLastEnabledTokenKeepsOriginalList() throws Exception {
        Path file = writeTokens();
        TokenStore store = new TokenStore(file);
        AdminException error = assertThrows(AdminException.class, () -> store.setEnabled("alpha", false));
        assertEquals(40000, error.code());
        assertTrue(ForwardingRequestTokens.authorize(11L).accepted());
        assertTrue(Files.readString(file).contains("\"enabled\":true")
                || Files.readString(file).contains("\"enabled\": true"));
    }

    private Path writeTokens() throws Exception {
        Path file = folder.getRoot().toPath().resolve("req-tokens.json");
        Files.writeString(file, """
                [{"name":"alpha","enabled":true,"token":11}]
                """);
        ForwardingRequestTokens.loadServerFile(file);
        return file;
    }
}
