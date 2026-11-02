package org.wlpiaoyi.framework.utils.thread;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * <p><b>{@code @description:}</b>
 * 针对手动 taskId 提交与 {@link ThreadPoolExecutor#isTaskRunning(String)} 的专项测试
 * <ul>
 *   <li>{@link ThreadPoolExecutor#submit(String, Runnable, Object)}</li>
 *   <li>{@link ThreadPoolExecutor#submit(String, Runnable)}</li>
 *   <li>{@link ThreadPoolExecutor#isTaskRunning(String)}</li>
 * </ul>
 * </p>
 */
public class ThreadPoolExecutorTaskIdTest {

    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");

    private ThreadPoolExecutor threadPool;

    private void log(String message) {
        System.out.println("[" + DATE_FORMAT.format(new Date()) + "] [" + Thread.currentThread().getName() + "] " + message);
    }

    @Before
    public void setUp() {
        threadPool = ThreadPoolExecutorBuilder.newBuilder()
                .corePoolSize(2)
                .maximumPoolSize(2)
                .keepAliveTime(10, TimeUnit.SECONDS)
                .workQueueCount(10)
                .threadNamePrefix("taskid-pool")
                .build();
        log("线程池创建完成，核心线程数: 2, 最大线程数: 2, 队列容量: 10");
    }

    @After
    public void tearDown() throws Exception {
        if (threadPool != null && !threadPool.isShutdown()) {
            threadPool.shutdownNow();
            threadPool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    // ------------------------------------------------------------------
    // isTaskRunning 基础边界
    // ------------------------------------------------------------------

    @Test
    public void testIsTaskRunning_unknownTaskId_returnsFalse() {
        log("=== 未提交过的 taskId 应返回 false ===");
        assertFalse(threadPool.isTaskRunning("never-submitted"));
    }

    @Test
    public void testIsTaskRunning_blankTaskId_returnsFalse() {
        log("=== 空白 taskId 应返回 false 且不抛异常 ===");
        assertFalse(threadPool.isTaskRunning(null));
        assertFalse(threadPool.isTaskRunning(""));
    }

    @Test
    public void testIsTaskRunning_simpleSubmitNotTracked() throws Exception {
        log("=== 简单提交（无 taskId）的任务不纳入管理 ===");
        CountDownLatch release = new CountDownLatch(1);
        Future<String> future = threadPool.submit((taskId, param) -> {
            release.await();
            return "ok";
        }, "x");

        assertEquals("简单提交不应占用活跃任务计数", 0, threadPool.getActiveTaskCount());
        release.countDown();
        assertEquals("ok", future.get(2, TimeUnit.SECONDS));
    }

    // ------------------------------------------------------------------
    // 手动 taskId 提交：正常路径
    // ------------------------------------------------------------------

    @Test
    public void testSubmitWithTaskId_runningReportsTrue_andTaskIdPassedIn() throws Exception {
        log("=== 手动 taskId 提交，运行中 isTaskRunning 为 true，且 taskId 正确传入 ===");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> receivedTaskId = new AtomicReference<>();

        Future<Integer> future = threadPool.submit("manual-1", (taskId, text) -> {
            receivedTaskId.set(taskId);
            started.countDown();
            release.await();
            return text.length();
        }, "hello");

        assertTrue("任务应已启动", started.await(2, TimeUnit.SECONDS));
        assertTrue("运行中应为 true", threadPool.isTaskRunning("manual-1"));
        assertEquals("活跃任务数应为 1", 1, threadPool.getActiveTaskCount());
        assertEquals("taskId 应传给任务体", "manual-1", receivedTaskId.get());

        release.countDown();
        assertEquals(Integer.valueOf(5), future.get(2, TimeUnit.SECONDS));
        log("任务执行完成");
    }

    @Test
    public void testSubmitWithTaskId_noParamOverload() throws Exception {
        log("=== 无参重载 submit(String, Runnable) ===");
        Future<String> future = threadPool.submit("no-param", (taskId, param) -> {
            assertNull("无参提交时 param 应为 null", param);
            return "id=" + taskId;
        });
        assertEquals("id=no-param", future.get(2, TimeUnit.SECONDS));
    }

    @Test
    public void testSubmitWithTaskId_finishedReportsFalse_andCanResubmit() throws Exception {
        log("=== 任务正常结束后 isTaskRunning 为 false，且同 taskId 可再次提交 ===");
        Future<String> first = threadPool.submit("reuse", (taskId, param) -> "first", (Object) null);
        assertEquals("first", first.get(2, TimeUnit.SECONDS));

        assertFalse("结束后应为 false", threadPool.isTaskRunning("reuse"));
        assertEquals("结束后活跃任务数应归零", 0, threadPool.getActiveTaskCount());

        Future<String> second = threadPool.submit("reuse", (taskId, param) -> "second", (Object) null);
        assertEquals("second", second.get(2, TimeUnit.SECONDS));
        assertFalse(threadPool.isTaskRunning("reuse"));
    }

    @Test
    public void testSubmitWithTaskId_queuedTaskReportsTrue() throws Exception {
        log("=== 排队中（尚未开始执行）的任务也应视为运行中 ===");
        // 线程池最大 2 个线程，先用 2 个阻塞任务占满
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch bothStarted = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            threadPool.submit((taskId, param) -> {
                bothStarted.countDown();
                block.await();
                return null;
            }, (Object) null);
        }
        assertTrue(bothStarted.await(2, TimeUnit.SECONDS));

        AtomicInteger executed = new AtomicInteger();
        Future<String> queued = threadPool.submit("queued", (taskId, param) -> {
            executed.incrementAndGet();
            return "done";
        }, (Object) null);

        assertEquals("排队任务尚未执行", 0, executed.get());
        assertTrue("排队中应为 true", threadPool.isTaskRunning("queued"));

        block.countDown();
        assertEquals("done", queued.get(2, TimeUnit.SECONDS));
        assertFalse("执行完后应为 false", threadPool.isTaskRunning("queued"));
    }

    @Test
    public void testSubmitWithTaskParams_delayedTaskReportsTrueDuringDelay() throws Exception {
        log("=== 延迟执行的任务，在延迟等待期间也应视为运行中 ===");
        AtomicInteger executed = new AtomicInteger();
        TaskParams params = TaskParams.builder()
                .taskId("delayed")
                .forcible(false)
                .durationSecond(0.5)
                .build();

        Future<String> future = threadPool.submit(params, (taskId, param) -> {
            executed.incrementAndGet();
            return "late";
        }, (Object) null);

        Thread.sleep(100);
        assertEquals("延迟期间任务体不应执行", 0, executed.get());
        assertTrue("延迟期间应为 true", threadPool.isTaskRunning("delayed"));

        assertEquals("late", future.get(2, TimeUnit.SECONDS));
        assertFalse(threadPool.isTaskRunning("delayed"));
    }

    // ------------------------------------------------------------------
    // 手动 taskId 提交：重复与异常路径
    // ------------------------------------------------------------------

    @Test
    public void testSubmitWithTaskId_duplicateWhileRunning_throwsAndKeepsOriginal() throws Exception {
        log("=== 同 taskId 任务运行中再次提交应抛 IllegalStateException，且不影响原任务 ===");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger secondExecuted = new AtomicInteger();

        Future<String> original = threadPool.submit("dup", (taskId, param) -> {
            started.countDown();
            release.await();
            return "original";
        }, (Object) null);
        assertTrue(started.await(2, TimeUnit.SECONDS));

        try {
            threadPool.submit("dup", (taskId, param) -> {
                secondExecuted.incrementAndGet();
                return "second";
            }, (Object) null);
            fail("应抛出 IllegalStateException");
        } catch (IllegalStateException e) {
            log("捕获预期异常: " + e.getMessage());
            assertTrue("异常信息应包含 taskId", e.getMessage().contains("dup"));
        }

        assertFalse("原任务不应被取消", original.isCancelled());
        assertFalse("原任务不应被中断结束", original.isDone());
        assertTrue("原任务仍在运行", threadPool.isTaskRunning("dup"));
        assertEquals("仍只有一个活跃任务", 1, threadPool.getActiveTaskCount());

        release.countDown();
        assertEquals("original", original.get(2, TimeUnit.SECONDS));
        assertEquals("第二个任务体不应执行", 0, secondExecuted.get());
        assertFalse(threadPool.isTaskRunning("dup"));
    }

    @Test
    public void testSubmitWithTaskId_duplicateWhileQueued_throws() throws Exception {
        log("=== 同 taskId 任务排队中再次提交也应抛异常 ===");
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch bothStarted = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            threadPool.submit((taskId, param) -> {
                bothStarted.countDown();
                block.await();
                return null;
            }, (Object) null);
        }
        assertTrue(bothStarted.await(2, TimeUnit.SECONDS));

        Future<String> queued = threadPool.submit("q-dup", (taskId, param) -> "q", (Object) null);
        try {
            threadPool.submit("q-dup", (taskId, param) -> "again", (Object) null);
            fail("应抛出 IllegalStateException");
        } catch (IllegalStateException e) {
            log("捕获预期异常: " + e.getMessage());
        }

        block.countDown();
        assertEquals("q", queued.get(2, TimeUnit.SECONDS));
    }

    @Test
    public void testSubmitWithTaskId_blankTaskId_throws() {
        log("=== taskId 为 null / 空串时应抛异常 ===");
        // 注意：ValueUtils.isBlank(String) 为 isEmpty 语义（不 trim），纯空格 taskId 在本项目中视为合法 ID
        String[] blanks = {null, ""};
        for (String blank : blanks) {
            try {
                threadPool.submit(blank, (taskId, param) -> "x", (Object) null);
                fail("taskId=[" + blank + "] 应抛出 RuntimeException");
            } catch (RuntimeException e) {
                log("taskId=[" + blank + "] 捕获预期异常: " + e.getMessage());
            }
        }
        assertEquals(0, threadPool.getActiveTaskCount());
    }

    @Test
    public void testIsTaskRunning_afterTaskThrows_returnsFalse() throws Exception {
        log("=== 任务抛异常结束后 isTaskRunning 为 false，且可重新提交 ===");
        Future<String> failing = threadPool.submit("boom", (taskId, param) -> {
            throw new IllegalArgumentException("boom!");
        }, (Object) null);

        try {
            failing.get(2, TimeUnit.SECONDS);
            fail("应抛出 ExecutionException");
        } catch (ExecutionException e) {
            assertTrue(e.getCause() instanceof IllegalArgumentException);
            log("捕获预期异常: " + e.getCause().getMessage());
        }

        assertFalse("异常结束后应为 false", threadPool.isTaskRunning("boom"));
        assertEquals(0, threadPool.getActiveTaskCount());

        Future<String> retry = threadPool.submit("boom", (taskId, param) -> "recovered", (Object) null);
        assertEquals("recovered", retry.get(2, TimeUnit.SECONDS));
    }

    @Test
    public void testIsTaskRunning_afterCancel_returnsFalse() throws Exception {
        log("=== 任务被取消后 isTaskRunning 为 false，且可重新提交 ===");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);

        Future<String> future = threadPool.submit("cancel-me", (taskId, param) -> {
            started.countDown();
            try {
                Thread.sleep(10_000);
                return "should-not-finish";
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
        }, (Object) null);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertTrue(threadPool.isTaskRunning("cancel-me"));

        assertTrue("取消应成功", threadPool.cancelTask("cancel-me"));
        assertTrue("任务应收到中断", interrupted.await(2, TimeUnit.SECONDS));
        assertTrue(future.isCancelled());
        assertFalse("取消后应为 false", threadPool.isTaskRunning("cancel-me"));
        assertEquals(0, threadPool.getActiveTaskCount());

        Future<String> again = threadPool.submit("cancel-me", (taskId, param) -> "again", (Object) null);
        assertEquals("again", again.get(2, TimeUnit.SECONDS));
    }

    @Test
    public void testCancelQueuedTask_thenResubmitSameTaskId() throws Exception {
        log("=== 取消排队中的任务（runEnd 不会触发）后，同 taskId 仍可再次提交 ===");
        CountDownLatch block = new CountDownLatch(1);
        CountDownLatch bothStarted = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            threadPool.submit((taskId, param) -> {
                bothStarted.countDown();
                block.await();
                return null;
            }, (Object) null);
        }
        assertTrue(bothStarted.await(2, TimeUnit.SECONDS));

        AtomicInteger executed = new AtomicInteger();
        Future<String> queued = threadPool.submit("q-cancel", (taskId, param) -> {
            executed.incrementAndGet();
            return "x";
        }, (Object) null);
        assertTrue(threadPool.isTaskRunning("q-cancel"));

        assertTrue(threadPool.cancelTask("q-cancel"));
        assertTrue(queued.isCancelled());
        assertFalse(threadPool.isTaskRunning("q-cancel"));

        Future<String> resubmitted = threadPool.submit("q-cancel", (taskId, param) -> "resubmitted", (Object) null);
        block.countDown();
        assertEquals("resubmitted", resubmitted.get(2, TimeUnit.SECONDS));
        assertEquals("被取消的排队任务体不应执行", 0, executed.get());
    }

    // ------------------------------------------------------------------
    // 与 forcible 的交互
    // ------------------------------------------------------------------

    @Test
    public void testForcibleSubmit_replacesRunningTask_andIsTaskRunningTracksNewOne() throws Exception {
        log("=== forcible=true 覆盖运行中的同 taskId 任务，isTaskRunning 跟踪新任务 ===");
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch firstInterrupted = new CountDownLatch(1);

        TaskParams nonForcible = TaskParams.builder().taskId("force").forcible(false).durationSecond(0).build();
        Future<String> first = threadPool.submit(nonForcible, (taskId, param) -> {
            firstStarted.countDown();
            try {
                Thread.sleep(10_000);
                return "first";
            } catch (InterruptedException e) {
                firstInterrupted.countDown();
                throw e;
            }
        }, (Object) null);
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

        // 非强制再提交 -> 异常
        try {
            threadPool.submit("force", (taskId, param) -> "x", (Object) null);
            fail("非强制重复提交应抛异常");
        } catch (IllegalStateException expected) {
            log("非强制重复提交捕获预期异常");
        }

        // 强制再提交 -> 取消旧任务
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch secondRelease = new CountDownLatch(1);
        TaskParams forcible = TaskParams.builder().taskId("force").forcible(true).durationSecond(0).build();
        Future<String> second = threadPool.submit(forcible, (taskId, param) -> {
            secondStarted.countDown();
            secondRelease.await();
            return "second";
        }, (Object) null);

        assertTrue("旧任务应被中断", firstInterrupted.await(2, TimeUnit.SECONDS));
        assertTrue(first.isCancelled());
        assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
        assertTrue("新任务运行中应为 true", threadPool.isTaskRunning("force"));
        assertEquals(1, threadPool.getActiveTaskCount());

        secondRelease.countDown();
        assertEquals("second", second.get(2, TimeUnit.SECONDS));
        assertFalse(threadPool.isTaskRunning("force"));
    }

    // ------------------------------------------------------------------
    // 并发场景
    // ------------------------------------------------------------------

    @Test
    public void testConcurrentSubmitSameTaskId_onlyOneSucceeds() throws Exception {
        log("=== 多线程并发提交同一 taskId，恰好一个成功，其余抛异常 ===");
        int threads = 8;
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch allDone = new CountDownLatch(threads);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicInteger executed = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            new Thread(() -> {
                try {
                    go.await();
                    threadPool.submit("race", (taskId, param) -> {
                        executed.incrementAndGet();
                        release.await();
                        return "ok";
                    }, (Object) null);
                    success.incrementAndGet();
                } catch (IllegalStateException e) {
                    rejected.incrementAndGet();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    allDone.countDown();
                }
            }, "racer-" + i).start();
        }

        go.countDown();
        assertTrue(allDone.await(5, TimeUnit.SECONDS));

        log("成功: " + success.get() + ", 拒绝: " + rejected.get());
        assertEquals("恰好一个提交成功", 1, success.get());
        assertEquals("其余均被拒绝", threads - 1, rejected.get());
        assertTrue(threadPool.isTaskRunning("race"));
        assertEquals(1, threadPool.getActiveTaskCount());

        release.countDown();
        Thread.sleep(200);
        assertEquals("任务体只执行一次", 1, executed.get());
        assertFalse(threadPool.isTaskRunning("race"));
    }

    @Test
    public void testMultipleDistinctTaskIds_trackedIndependently() throws Exception {
        log("=== 多个不同 taskId 独立跟踪 ===");
        // 线程池 2 线程 + 队列，提交 4 个不同 taskId 的阻塞任务
        CountDownLatch release = new CountDownLatch(1);
        String[] ids = {"t1", "t2", "t3", "t4"};
        for (String id : ids) {
            threadPool.submit(id, (taskId, param) -> {
                release.await();
                return taskId;
            }, (Object) null);
        }

        for (String id : ids) {
            assertTrue(id + " 应为运行中", threadPool.isTaskRunning(id));
        }
        assertEquals(4, threadPool.getActiveTaskCount());
        assertFalse(threadPool.isTaskRunning("t5"));

        // 取消其中一个，不影响其他
        assertTrue(threadPool.cancelTask("t3"));
        assertFalse(threadPool.isTaskRunning("t3"));
        assertTrue(threadPool.isTaskRunning("t1"));
        assertTrue(threadPool.isTaskRunning("t2"));
        assertTrue(threadPool.isTaskRunning("t4"));
        assertEquals(3, threadPool.getActiveTaskCount());

        release.countDown();
        threadPool.shutdown();
        assertTrue(threadPool.awaitTermination(5, TimeUnit.SECONDS));
        for (String id : ids) {
            assertFalse(id + " 结束后应为 false", threadPool.isTaskRunning(id));
        }
        assertEquals(0, threadPool.getActiveTaskCount());
    }

    @Test
    public void testConcurrentSubmitSameTaskId_repeatedRounds() throws Exception {
        log("=== 多轮并发提交同一 taskId，每轮恰好一个成功 ===");
        int rounds = 20;
        int threads = 6;
        for (int r = 0; r < rounds; r++) {
            final String taskId = "round-" + r;
            CountDownLatch go = new CountDownLatch(1);
            CountDownLatch allDone = new CountDownLatch(threads);
            AtomicInteger success = new AtomicInteger();
            AtomicInteger executed = new AtomicInteger();
            for (int i = 0; i < threads; i++) {
                new Thread(() -> {
                    try {
                        go.await();
                        threadPool.submit(taskId, (id, p) -> {
                            executed.incrementAndGet();
                            return null;
                        }, (Object) null);
                        success.incrementAndGet();
                    } catch (IllegalStateException ignore) {
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    } finally {
                        allDone.countDown();
                    }
                }).start();
            }
            go.countDown();
            assertTrue(allDone.await(5, TimeUnit.SECONDS));
            // 任务体极短，部分线程可能在首个任务结束后才提交，此时允许成功；但同一时刻最多一个在跑，
            // 因此 成功数 == 实际执行数
            Thread.sleep(50);
            assertEquals("第 " + r + " 轮：成功提交数应等于实际执行数", success.get(), executed.get());
            assertTrue("第 " + r + " 轮：至少一个成功", success.get() >= 1);
        }
    }

    @Test
    public void testCallerRunsPolicy_taskFinishedBeforeRegistered_notTracked() throws Exception {
        log("=== CallerRunsPolicy 下任务在调用线程同步执行完毕，不应残留在管理表中 ===");
        ThreadPoolExecutor tinyPool = ThreadPoolExecutorBuilder.newBuilder()
                .corePoolSize(1)
                .maximumPoolSize(1)
                .workQueueCount(1)
                .threadNamePrefix("tiny")
                .callerRunsPolicy()
                .build();
        try {
            CountDownLatch block = new CountDownLatch(1);
            CountDownLatch started = new CountDownLatch(1);
            // 1 个占满线程 + 1 个占满队列
            tinyPool.submit((taskId, param) -> { started.countDown(); block.await(); return null; }, (Object) null);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            tinyPool.submit((taskId, param) -> { block.await(); return null; }, (Object) null);

            String callerThread = Thread.currentThread().getName();
            AtomicReference<String> execThread = new AtomicReference<>();
            Future<String> future = tinyPool.submit("caller-runs", (taskId, param) -> {
                execThread.set(Thread.currentThread().getName());
                return "sync";
            }, (Object) null);

            assertEquals("应在调用线程同步执行", callerThread, execThread.get());
            assertTrue(future.isDone());
            assertEquals("sync", future.get());
            assertFalse("已结束的任务不应被视为运行中", tinyPool.isTaskRunning("caller-runs"));
            assertEquals("不应残留登记", 0, tinyPool.getActiveTaskCount());

            // 同 taskId 可立即再次提交
            Future<String> again = tinyPool.submit("caller-runs", (taskId, param) -> "again", (Object) null);
            assertEquals("again", again.get());

            block.countDown();
        } finally {
            tinyPool.shutdownNow();
            tinyPool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testIsTaskRunning_afterShutdownNow_returnsFalse() throws Exception {
        log("=== shutdownNow 后所有任务应为非运行状态 ===");
        CountDownLatch started = new CountDownLatch(1);
        threadPool.submit("shutdown-me", (taskId, param) -> {
            started.countDown();
            Thread.sleep(10_000);
            return null;
        }, (Object) null);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertTrue(threadPool.isTaskRunning("shutdown-me"));

        List<java.lang.Runnable> pending = threadPool.shutdownNow();
        log("shutdownNow 返回未执行任务数: " + pending.size());
        assertTrue(threadPool.awaitTermination(5, TimeUnit.SECONDS));
        assertFalse("shutdownNow 后应为 false", threadPool.isTaskRunning("shutdown-me"));
    }
}
