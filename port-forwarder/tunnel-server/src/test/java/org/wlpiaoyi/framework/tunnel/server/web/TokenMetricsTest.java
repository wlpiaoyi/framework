package org.wlpiaoyi.framework.tunnel.server.web;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;

import static org.junit.Assert.*;

public class TokenMetricsTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void loadReadsPersistedCountsWithoutRewritingFiles() throws Exception {
        Path dir = folder.newFolder("token-metrics").toPath();
        Path file = dir.resolve("alpha.json");
        Files.writeString(file, "{\"name\":\"alpha\",\"upBytes\":\"12\",\"downBytes\":34}");
        FileTime before = Files.getLastModifiedTime(file);
        TokenMetrics metrics = new TokenMetrics(dir, new Object());
        metrics.load();
        metrics.retain(Set.of("alpha"));
        assertEquals(12L, metrics.upBytes("alpha"));
        assertEquals(34L, metrics.downBytes("alpha"));
        assertEquals(before, Files.getLastModifiedTime(file));
        metrics.abort();
    }

    @Test
    public void resetWritesZeroImmediately() throws Exception {
        Path dir = folder.newFolder("metrics-reset").toPath();
        TokenMetrics metrics = new TokenMetrics(dir, new Object());
        metrics.load();
        metrics.addUp("alpha", 9);
        metrics.reset("alpha");
        assertEquals(0L, metrics.upBytes("alpha"));
        assertTrue(Files.readString(dir.resolve("alpha.json")).contains("\"upBytes\":0"));
        metrics.abort();
    }
}
