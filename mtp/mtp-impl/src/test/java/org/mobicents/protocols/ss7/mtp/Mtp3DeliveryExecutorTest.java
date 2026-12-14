package org.mobicents.protocols.ss7.mtp;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Tests the MTP3 delivery executor: threads are created before messages are queued, saturation drops messages
 * without failing the caller, and dropped messages are counted and reported.
 *
 * @author ajimenez, created on 14/12/26.
 */
public class Mtp3DeliveryExecutorTest {

    private TestMtp3UserPart userPart;
    private CountDownLatch gate;

    @AfterMethod
    public void tearDown() throws Exception {
        if (gate != null) {
            gate.countDown();
            gate = null;
        }
        if (userPart != null) {
            // let accepted messages drain so stop() does not log "not started" drops
            // (after enableMetrics the executor is a Micrometer wrapper, not a ThreadPoolExecutor)
            Object executor = userPart.getMsgDeliveryExecutor();
            if (executor instanceof ThreadPoolExecutor) {
                ThreadPoolExecutor tpe = (ThreadPoolExecutor) executor;
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while ((!tpe.getQueue().isEmpty() || tpe.getActiveCount() > 0) && System.nanoTime() < end) {
                    Thread.sleep(5);
                }
            }
            userPart.stop();
            userPart = null;
        }
        TestMtp3UserPart.clearProperties();
    }

    private ThreadPoolExecutor pool() {
        return (ThreadPoolExecutor) userPart.getMsgDeliveryExecutor();
    }

    private TestMtp3UserPart.CountingListener blockedListener() {
        gate = new CountDownLatch(1);
        TestMtp3UserPart.CountingListener listener = new TestMtp3UserPart.CountingListener(gate, 0);
        userPart.addMtp3UserPartListener(listener);
        return listener;
    }

    @Test
    public void poolIsConfiguredWithCoreEqualToMax() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(6, "250");
        ThreadPoolExecutor executor = pool();
        assertEquals(executor.getCorePoolSize(), 6);
        assertEquals(executor.getMaximumPoolSize(), 6);
        assertTrue(executor.allowsCoreThreadTimeOut());
        assertEquals(executor.getQueue().remainingCapacity(), 250);
    }

    @Test
    public void burstBelowPoolSizeCreatesOneThreadPerMessageAndQueuesNothing() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(4, "10");
        blockedListener();
        for (int i = 0; i < 3; i++) {
            userPart.submit();
        }
        assertEquals(pool().getPoolSize(), 3);
        assertEquals(pool().getQueue().size(), 0);
    }

    @Test
    public void burstAbovePoolSizeCapsThreadsAndQueuesTheRest() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(4, "10");
        blockedListener();
        for (int i = 0; i < 4 + 5; i++) {
            userPart.submit();
        }
        assertEquals(pool().getPoolSize(), 4);
        assertEquals(pool().getQueue().size(), 5);
        assertEquals(userPart.getRejectedMessageCount(), 0);
    }

    @Test
    public void idlePoolShrinksAndGrowsAgainOnDemand() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(4, "10");
        TestMtp3UserPart.CountingListener listener = new TestMtp3UserPart.CountingListener(null, 0);
        userPart.addMtp3UserPartListener(listener);
        pool().setKeepAliveTime(50, TimeUnit.MILLISECONDS);

        for (int i = 0; i < 4; i++) {
            userPart.submit();
        }
        assertTrue(listener.awaitDelivered(4, 5000));
        assertTrue(waitForPoolSize(0, 5000), "idle threads should terminate, pool size = " + pool().getPoolSize());

        userPart.submit();
        assertTrue(listener.awaitDelivered(5, 5000));
    }

    private boolean waitForPoolSize(int expected, long timeoutMs) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (pool().getPoolSize() != expected && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        return pool().getPoolSize() == expected;
    }

    @Test
    public void rejectionHandlerNeverThrowsCountsAndLogsOnlyFirstAndEveryThousandth() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(1, "1");
        RejectedExecutionHandler handler = userPart.createRejectedExecutionHandler();
        Runnable noop = new Runnable() {
            @Override
            public void run() {
            }
        };

        LogCapture capture = LogCapture.attach(Mtp3UserPartBaseImpl.class);
        try {
            for (int i = 0; i < 2001; i++) {
                handler.rejectedExecution(noop, pool());
            }
        } finally {
            capture.detach();
        }

        assertEquals(userPart.getRejectedMessageCount(), 2001);
        assertEquals(capture.count("ERROR", "message dropped"), 3);
        assertEquals(capture.count("ERROR", "Dropped so far: 1"), 2); // "...: 1" and "...: 1000"
        assertEquals(capture.count("ERROR", "Dropped so far: 2000"), 1);
        assertEquals(capture.count("ERROR", "Dropped so far: 2001"), 0);
    }

    @Test
    public void saturatedUserPartDoesNotThrowToTheCaller() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(2, "3");
        TestMtp3UserPart.CountingListener listener = blockedListener();

        // 2 running + 3 queued = 5 accepted, the other 20 are dropped
        for (int i = 0; i < 25; i++) {
            userPart.submit();
        }
        assertEquals(userPart.getRejectedMessageCount(), 20);
        assertEquals(pool().getPoolSize(), 2);
        assertEquals(pool().getQueue().size(), 3);

        gate.countDown();
        assertTrue(listener.awaitDelivered(5, 5000));
        assertFalse(listener.awaitDelivered(6, 200), "dropped messages must not be delivered");

        // recovery: capacity is free again
        userPart.submit();
        assertTrue(listener.awaitDelivered(6, 5000));
        assertEquals(userPart.getRejectedMessageCount(), 20);
    }

    @Test
    public void metricIncludesDropsBeforeAndAfterEnableMetrics() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(1, "1");
        blockedListener();

        // 1 running + 1 queued, 3 dropped before metrics are enabled
        for (int i = 0; i < 5; i++) {
            userPart.submit();
        }
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        userPart.enableMetrics(registry);
        assertEquals(registry.get("mtp3_delivery_rejected").counter().count(), 3.0);

        for (int i = 0; i < 2; i++) {
            userPart.submit();
        }
        assertEquals(registry.get("mtp3_delivery_rejected").counter().count(), 5.0);
    }
}
