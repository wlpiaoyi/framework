package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.*;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.TUNNEL_REQUEST;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.TUNNEL_RESPONSE;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.OutputMode.DASHBOARD;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.OutputMode.LOGS;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.OutputMode.SILENT;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.resolveDebugEnabled;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.resolveOutputMode;

public class ForwardingOutputModeTest {
    @Test
    public void defaultsToLogsForEachSide() throws IOException {
        assertEquals(LOGS, resolveOutputMode(Map.of(), TUNNEL_REQUEST));
        assertEquals(LOGS, resolveOutputMode(Map.of(), TUNNEL_RESPONSE));
    }

    @Test
    public void distinguishesDashboardAndSilentMode() throws IOException {
        assertEquals(DASHBOARD, resolveOutputMode(Map.of("outputMode", "dashboard"), TUNNEL_REQUEST));
        assertEquals(SILENT, resolveOutputMode(Map.of("outputMode", "silent"), TUNNEL_REQUEST));
        assertEquals(SILENT, resolveOutputMode(Map.of("outputMode", "silent"), TUNNEL_RESPONSE));

        IOException error = assertThrows(IOException.class,
                () -> resolveOutputMode(Map.of("outputMode", "dashboard"), TUNNEL_RESPONSE));
        assertTrue(error.getMessage().contains("response.json"));
    }

    @Test
    public void ignoresRemovedLegacyFlagForEachSide() throws IOException {
        var oldConfig = Map.of("logEnabled", false);
        assertEquals(LOGS, resolveOutputMode(oldConfig, TUNNEL_REQUEST));
        assertEquals(LOGS, resolveOutputMode(oldConfig, TUNNEL_RESPONSE));
        assertEquals(SILENT, resolveOutputMode(Map.of("outputMode", "silent", "logEnabled", true), TUNNEL_RESPONSE));
    }

    @Test
    public void invalidExplicitValuesFailInsteadOfFallingBack() {
        assertThrows(IOException.class, () -> resolveOutputMode(Map.of("outputMode", "typo"), TUNNEL_REQUEST));
        assertThrows(IOException.class, () -> resolveOutputMode(Map.of("outputMode", false), TUNNEL_REQUEST));
        assertThrows(IOException.class, () -> resolveOutputMode(Collections.singletonMap("outputMode", null), TUNNEL_REQUEST));
    }

    @Test
    public void debugSwitchDefaultsOffAndRequiresJsonBooleanForBothSides() throws IOException {
        for (var side : ForwardUtils.ConfigSide.values()) {
            assertFalse(resolveDebugEnabled(Map.of(), side));
            assertFalse(resolveDebugEnabled(Map.of("debugEnabled", false), side));
            assertTrue(resolveDebugEnabled(Map.of("debugEnabled", true), side));
            assertThrows(IOException.class, () -> resolveDebugEnabled(Map.of("debugEnabled", "true"), side));
            assertThrows(IOException.class, () -> resolveDebugEnabled(Collections.singletonMap("debugEnabled", null), side));
        }
    }
}
