package org.wlpiaoyi.framework.forwarding.utils.socket;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ForwardingPortStatsTest {
    @Test
    public void summaryShowsSimultaneousPeakEvenAfterAllConnectionsClose() {
        var counts = new ForwardingPortStats.ConnectionCounts();
        var first = new ForwardingPortStats.Row(8080, "first");
        var second = new ForwardingPortStats.Row(8081, "second");
        counts.open(first);
        counts.open(first);
        counts.close(first);
        counts.close(first);
        counts.open(second);
        counts.open(second);
        counts.close(first); // An already empty port must not decrease the total.
        assertEquals(new ForwardingPortStats.ConnectionTotals(2, 2), counts.snapshot());
        counts.open(first);
        assertEquals(new ForwardingPortStats.ConnectionTotals(3, 3), counts.snapshot());
        counts.close(second);
        counts.close(first);
        counts.close(second);
        assertEquals(2, first.peakConnections);
        assertEquals(2, second.peakConnections);

        var summary = new StringBuilder();
        ForwardingConsoleDashboard.appendSummaryRow(summary, List.of(first, second), counts.snapshot());
        String[] columns = summary.toString().replaceAll("\u001B\\[[0-9;]*m", "").split("│", -1);
        assertEquals("合计", columns[1].strip());
        assertEquals("0", columns[4].strip());
        assertEquals("3", columns[9].strip()); // The sum of the port peaks would incorrectly be 4.
    }

    @Test
    public void concurrentConnectionsKeepBothPerPortAndGlobalPeaks() throws Exception {
        var counts = new ForwardingPortStats.ConnectionCounts();
        var first = new ForwardingPortStats.Row(8080, "first");
        var second = new ForwardingPortStats.Row(8081, "second");
        var opened = new CountDownLatch(32);
        var release = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 32; i++) {
                var row = i % 2 == 0 ? first : second;
                tasks.add(executor.submit(() -> {
                    counts.open(row);
                    opened.countDown();
                    try {
                        assertTrue(release.await(10, TimeUnit.SECONDS));
                    } finally {
                        counts.close(row);
                    }
                    return null;
                }));
            }
            try {
                assertTrue(opened.await(5, TimeUnit.SECONDS));
                assertEquals(new ForwardingPortStats.ConnectionTotals(32, 32), counts.snapshot());
                assertEquals(16, first.peakConnections);
                assertEquals(16, second.peakConnections);
            } finally {
                release.countDown();
            }
            for (var task : tasks) task.get(5, TimeUnit.SECONDS);
        }
        assertEquals(new ForwardingPortStats.ConnectionTotals(0, 32), counts.snapshot());
    }
}
