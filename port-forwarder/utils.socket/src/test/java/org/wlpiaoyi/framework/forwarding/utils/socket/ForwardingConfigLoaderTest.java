package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.TUNNEL_REQUEST;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.TUNNEL_RESPONSE;

public class ForwardingConfigLoaderTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void mergesMultipleFilesAndResolvesNestedIncludesRelativeToTheirOwner() throws Exception {
        Path request = write("request.json", """
                {"host":"localhost:8282","timeOut":30,"dict":{
                  "18080":{"name":"main","host":"localhost:8080"},
                  "include":["project/ports.json","shared/ports.json"]
                }}
                """);
        write("project/ports.json", """
                {"18081":{"name":"project","host":"localhost:8081"},
                 "include":["../shared/ports.json"]}
                """);
        write("shared/ports.json", """
                {"18082":{"name":"shared","host":"localhost:8082"}}
                """);

        Map<?, ?> config = ForwardingConfigLoader.load(request, TUNNEL_REQUEST);
        Map<?, ?> routes = (Map<?, ?>) config.get("dict");
        assertEquals(List.of("18080", "18081", "18082"), new ArrayList<>(routes.keySet()));
        assertEquals("localhost:8282", config.get("host"));
        assertEquals(30, ((Number) config.get("timeOut")).intValue());
        assertEquals("localhost:8081", ((Map<?, ?>) routes.get("18081")).get("host"));
        assertEquals("shared", ((Map<?, ?>) routes.get("18082")).get("name"));
    }

    @Test
    public void reportsDuplicatePortsWithBothSourceFiles() throws Exception {
        Path request = write("request.json", """
                {"dict":{"include":["one.json","two.json"]}}
                """);
        write("one.json", """
                {"18080":{"host":"localhost:8080"}}
                """);
        write("two.json", """
                {"018080":{"host":"localhost:8081"}}
                """);
        IOException error = assertThrows(IOException.class, () -> ForwardingConfigLoader.load(request, TUNNEL_REQUEST));
        assertTrue(error.getMessage().contains("Duplicate forwarding listen port 18080"));
        assertTrue(error.getMessage().contains("one.json"));
        assertTrue(error.getMessage().contains("two.json"));
    }

    @Test
    public void reportsCircularIncludes() throws Exception {
        Path request = write("request.json", """
                {"dict":{"include":["project/ports.json"]}}
                """);
        write("project/ports.json", """
                {"include":["../request.json"]}
                """);
        IOException error = assertThrows(IOException.class, () -> ForwardingConfigLoader.load(request, TUNNEL_REQUEST));
        assertTrue(error.getMessage().contains("Circular forwarding include"));
        assertTrue(error.getMessage().contains("request.json"));
        assertTrue(error.getMessage().contains("ports.json"));
    }

    @Test
    public void reportsMissingIncludeInsteadOfUsingPartialConfig() throws Exception {
        Path request = write("request.json", """
                {"dict":{"include":["valid.json","missing.json"]}}
                """);
        write("valid.json", """
                {"18080":{"host":"localhost:8080"}}
                """);
        IOException error = assertThrows(IOException.class, () -> ForwardingConfigLoader.load(request, TUNNEL_REQUEST));
        assertTrue(error.getMessage().contains("missing.json"));
        assertTrue(error.getMessage().contains("request.json"));
    }

    @Test
    public void rejectsInvalidIncludeAndRouteEntries() throws Exception {
        Path request = write("request.json", """
                {"dict":{"include":"ports.json"}}
                """);
        assertThrows(IOException.class, () -> ForwardingConfigLoader.load(request, TUNNEL_REQUEST));

        write("request.json", """
                {"dict":{"include":["ports.json"]}}
                """);
        write("ports.json", """
                {"65536":{"host":"localhost:8080"}}
                """);
        IOException error = assertThrows(IOException.class, () -> ForwardingConfigLoader.load(request, TUNNEL_REQUEST));
        assertTrue(error.getMessage().contains("Invalid listen port '65536'"));
        assertTrue(error.getMessage().contains("ports.json"));
    }

    @Test
    public void readsExistingRequestWithoutIncludesAndLeavesResponseUntouched() throws Exception {
        Path request = write("request.json", """
                {"dict":{"18080":{"host":"localhost:8080"}}}
                """);
        Map<?, ?> routes = (Map<?, ?>) ForwardingConfigLoader.load(request, TUNNEL_REQUEST).get("dict");
        assertEquals(List.of("18080"), new ArrayList<>(routes.keySet()));

        Path response = write("response.json", """
                {"port":8282,"privateKey":"key.pri"}
                """);
        Map<?, ?> config = ForwardingConfigLoader.load(response, TUNNEL_RESPONSE);
        assertEquals(8282, ((Number) config.get("port")).intValue());
        assertFalse(config.containsKey("dict"));
    }

    private Path write(String name, String content) throws IOException {
        Path file = folder.getRoot().toPath().resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }
}
