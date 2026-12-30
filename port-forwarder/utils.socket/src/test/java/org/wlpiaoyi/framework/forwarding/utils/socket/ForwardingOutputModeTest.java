package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.*;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.REQUEST;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.ConfigSide.RESPONSE;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.OutputMode.DASHBOARD;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.OutputMode.LOGS;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.OutputMode.SILENT;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.resolveDebugEnabled;
import static org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils.resolveOutputMode;

public class ForwardingOutputModeTest {
    @Test
    public void defaultsToLogsForEachSide() throws IOException {
        assertEquals(LOGS, resolveOutputMode(Map.of(), REQUEST));
        assertEquals(LOGS, resolveOutputMode(Map.of(), RESPONSE));
    }

    @Test
    public void distinguishesDashboardAndSilentMode() throws IOException {
        assertEquals(DASHBOARD, resolveOutputMode(Map.of("outputMode", "dashboard"), REQUEST));
        assertEquals(SILENT, resolveOutputMode(Map.of("outputMode", "silent"), REQUEST));
        assertEquals(SILENT, resolveOutputMode(Map.of("outputMode", "silent"), RESPONSE));

        IOException error = assertThrows(IOException.class,
                () -> resolveOutputMode(Map.of("outputMode", "dashboard"), RESPONSE));
        assertTrue(error.getMessage().contains("response.json"));
    }

    @Test
    public void ignoresRemovedLegacyFlagForEachSide() throws IOException {
        var oldConfig = Map.of("logEnabled", false);
        assertEquals(LOGS, resolveOutputMode(oldConfig, REQUEST));
        assertEquals(LOGS, resolveOutputMode(oldConfig, RESPONSE));
        assertEquals(SILENT, resolveOutputMode(Map.of("outputMode", "silent", "logEnabled", true), RESPONSE));
    }

    @Test
    public void invalidExplicitValuesFailInsteadOfFallingBack() {
        assertThrows(IOException.class, () -> resolveOutputMode(Map.of("outputMode", "typo"), REQUEST));
        assertThrows(IOException.class, () -> resolveOutputMode(Map.of("outputMode", false), REQUEST));
        assertThrows(IOException.class, () -> resolveOutputMode(Collections.singletonMap("outputMode", null), REQUEST));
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
