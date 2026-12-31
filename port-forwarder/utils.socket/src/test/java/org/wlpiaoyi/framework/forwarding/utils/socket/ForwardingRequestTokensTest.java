package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class ForwardingRequestTokensTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void loadsEnabledAndDisabledLongTokens() throws Exception {
        Path file = write("req-tokens.json", """
                [
                  {"name":"wlpiaoyi","enabled":true,"token":1234567890},
                  {"name":"wlpiaoyi3","enabled":false,"token":1234567892}
                ]
                """);
        ForwardingRequestTokens.loadServerFile(file);
        assertEquals(1, ForwardingRequestTokens.enabledCount());
        assertEquals("wlpiaoyi", ForwardingRequestTokens.enabledNames());
        assertTrue(ForwardingRequestTokens.authorize(1234567890L).accepted());
        assertEquals("disabled", ForwardingRequestTokens.authorize(1234567892L).reason());
        assertEquals("unknown", ForwardingRequestTokens.authorize(1L).reason());
    }

    @Test
    public void acceptsFullLongRangeIncludingNegativeValues() throws Exception {
        Path file = write("req-tokens.json", """
                [{"name":"edge","enabled":true,"token":-9223372036854775808}]
                """);
        ForwardingRequestTokens.loadServerFile(file);
        assertTrue(ForwardingRequestTokens.authorize(Long.MIN_VALUE).accepted());
    }

    @Test
    public void rejectsStringDecimalAndOutOfRangeTokens() throws Exception {
        assertLoadFails("[{\"name\":\"a\",\"enabled\":true,\"token\":\"123\"}]", "long integer");
        assertLoadFails("[{\"name\":\"a\",\"enabled\":true,\"token\":1.5}]", "long integer");
        assertLoadFails("[{\"name\":\"a\",\"enabled\":true,\"token\":9223372036854775808}]", "long integer");
    }

    @Test
    public void rejectsMissingDisabledOnlyAndDuplicateEntries() throws Exception {
        IOException missing = assertThrows(IOException.class,
                () -> ForwardingRequestTokens.loadServerFile(folder.getRoot().toPath().resolve("missing.json")));
        assertTrue(missing.getMessage().contains("Cannot read token config"));

        assertLoadFails("[]", "at least one token");
        assertLoadFails("[{\"name\":\"a\",\"enabled\":false,\"token\":1}]", "at least one token");
        assertLoadFails("""
                [
                  {"name":"a","enabled":true,"token":1},
                  {"name":"a","enabled":true,"token":2}
                ]
                """, "Duplicate req-tokens name");
        assertLoadFails("""
                [
                  {"name":"a","enabled":true,"token":1},
                  {"name":"b","enabled":false,"token":1}
                ]
                """, "Duplicate req-tokens token");
    }

    @Test
    public void replaceServerTokensTakesEffectImmediately() throws Exception {
        Path file = write("req-tokens.json", """
                [{"name":"alpha","enabled":true,"token":11}]
                """);
        ForwardingRequestTokens.loadServerFile(file);
        ForwardingRequestTokens.replaceServerTokens(java.util.List.of(
                new ForwardingRequestTokens.ServerToken("alpha", false, 11L),
                new ForwardingRequestTokens.ServerToken("beta", true, 22L)
        ));
        assertEquals("disabled", ForwardingRequestTokens.authorize(11L).reason());
        assertTrue(ForwardingRequestTokens.authorize(22L).accepted());
        assertEquals("beta", ForwardingRequestTokens.enabledNames());
    }

    @Test
    public void loadsClientReqTokenAndRejectsInvalidValues() throws Exception {
        Path file = write("request.json", "{\"req-token\":1234567890}");
        ForwardingRequestTokens.loadClientToken(file);
        assertEquals(1234567890L, ForwardingRequestTokens.clientToken());

        Path missing = write("missing-token.json", "{\"host\":\"localhost:1\"}");
        IOException error = assertThrows(IOException.class, () -> ForwardingRequestTokens.loadClientToken(missing));
        assertTrue(error.getMessage().contains("req-token"));
    }

    private void assertLoadFails(String json, String fragment) throws Exception {
        Path file = write("bad-" + Math.abs(json.hashCode()) + ".json", json);
        IOException error = assertThrows(IOException.class, () -> ForwardingRequestTokens.loadServerFile(file));
        assertTrue(error.getMessage(), error.getMessage().contains(fragment));
    }

    private Path write(String name, String content) throws IOException {
        Path file = folder.getRoot().toPath().resolve(name);
        Files.writeString(file, content);
        return file;
    }
}
